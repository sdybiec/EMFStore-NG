package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.JdbcMetamodelTypeQuota;
import com.humanfactor.emf.repository.server.quota.JdbcOperationTypeQuota;
import com.humanfactor.emf.repository.server.quota.MetamodelTypeQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed per-metamodel-type quota (spec §4.1, §13.2, §14.7): a type's budget is
 * enforced fleet-wide across nodes, and lives in its own {@code metamodel_type_quota} table so it
 * never collides with the other scopes on the same datasource — even when the key strings are equal.
 */
class JdbcMetamodelTypeQuotaTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:mmtypequota-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void typeBudgetIsSharedAcrossNodes() {
        JdbcMetamodelTypeQuota nodeA = JdbcMetamodelTypeQuota.ofMaxOperations(ds, 10);
        JdbcMetamodelTypeQuota nodeB = JdbcMetamodelTypeQuota.ofMaxOperations(ds, 10);

        nodeA.reserve("Book", 6).confirm();
        assertThrows(MetamodelTypeQuotaExceededException.class, () -> nodeB.reserve("Book", 6));
        nodeB.reserve("Book", 4).confirm();

        assertEquals(new QuotaUsage(2, 10), nodeA.usage("Book"));
    }

    @Test
    void theMetamodelTypeTableDoesNotCollideWithOperationTypeOrOtherScopes() {
        // Same datasource, same key "Book" — the metamodel-type quota is independent of op-type/identity.
        JdbcOperationTypeQuota opType = JdbcOperationTypeQuota.ofMaxOperations(ds, 5);
        JdbcMetamodelTypeQuota mmType = JdbcMetamodelTypeQuota.ofMaxOperations(ds, 5);

        opType.reserve("Book", 5).confirm();
        mmType.reserve("Book", 5).confirm();

        assertEquals(new QuotaUsage(1, 5), opType.usage("Book"));
        assertEquals(new QuotaUsage(1, 5), mmType.usage("Book"));
        assertThrows(MetamodelTypeQuotaExceededException.class, () -> mmType.reserve("Book", 1));
    }
}
