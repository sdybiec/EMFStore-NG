package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.quota.JdbcOperationTypeQuota;
import com.humanfactor.emf.repository.server.quota.OperationTypeQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed per-operation-type quota (spec §4.2, §13.2, §14.7): a type's budget is
 * enforced fleet-wide across nodes, and lives in its own {@code op_type_quota} table so all quota
 * scopes coexist on one datasource — even when every key string is equal.
 */
class JdbcOperationTypeQuotaTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:optypequota-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void typeBudgetIsSharedAcrossNodes() {
        JdbcOperationTypeQuota nodeA = JdbcOperationTypeQuota.ofMaxOperations(ds, 10);
        JdbcOperationTypeQuota nodeB = JdbcOperationTypeQuota.ofMaxOperations(ds, 10);

        nodeA.reserve("AttributeOperation", 6).confirm();
        assertThrows(OperationTypeQuotaExceededException.class, () -> nodeB.reserve("AttributeOperation", 6));
        nodeB.reserve("AttributeOperation", 4).confirm();

        assertEquals(new QuotaUsage(2, 10), nodeA.usage("AttributeOperation"));
    }

    @Test
    void theOperationTypeTableDoesNotCollideWithOtherScopes() {
        // Same datasource, same key "x" — the op-type quota is independent of the identity quota.
        JdbcIdentityQuota identity = JdbcIdentityQuota.ofMaxOperations(ds, 5);
        JdbcOperationTypeQuota opType = JdbcOperationTypeQuota.ofMaxOperations(ds, 5);

        identity.reserve("x", 5).confirm();
        opType.reserve("x", 5).confirm();

        assertEquals(new QuotaUsage(1, 5), identity.usage("x"));
        assertEquals(new QuotaUsage(1, 5), opType.usage("x"));
        assertThrows(OperationTypeQuotaExceededException.class, () -> opType.reserve("x", 1));
    }
}
