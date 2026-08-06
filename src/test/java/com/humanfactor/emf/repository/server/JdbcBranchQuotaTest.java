package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.BranchQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.JdbcBranchQuota;
import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.quota.JdbcProjectQuota;
import com.humanfactor.emf.repository.server.quota.JdbcTenantQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed branch quota (spec §13.2, §14.7): a branch's budget is enforced
 * fleet-wide across nodes, and lives in its own {@code branch_quota} table so it never collides with
 * the identity, tenant, or project quotas on the same datasource — the four scopes coexist even when
 * every key string is equal.
 */
class JdbcBranchQuotaTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:branchquota-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void branchBudgetIsSharedAcrossNodes() {
        JdbcBranchQuota nodeA = JdbcBranchQuota.ofMaxOperations(ds, 10);
        JdbcBranchQuota nodeB = JdbcBranchQuota.ofMaxOperations(ds, 10);

        nodeA.reserve("proj/trunk", 6).confirm();
        assertThrows(BranchQuotaExceededException.class, () -> nodeB.reserve("proj/trunk", 6)); // seen fleet-wide
        nodeB.reserve("proj/trunk", 4).confirm();

        assertEquals(new QuotaUsage(2, 10), nodeA.usage("proj/trunk"));
    }

    @Test
    void allFourQuotaScopesCoexistOnOneDatasource() {
        // Same datasource, same key string "x" — four distinct tables, four independent budgets.
        JdbcIdentityQuota identity = JdbcIdentityQuota.ofMaxOperations(ds, 5);
        JdbcTenantQuota tenant = JdbcTenantQuota.ofMaxOperations(ds, 5);
        JdbcProjectQuota project = JdbcProjectQuota.ofMaxOperations(ds, 5);
        JdbcBranchQuota branch = JdbcBranchQuota.ofMaxOperations(ds, 5);

        identity.reserve("x", 5).confirm();
        tenant.reserve("x", 5).confirm();
        project.reserve("x", 5).confirm();
        branch.reserve("x", 5).confirm();

        assertEquals(new QuotaUsage(1, 5), identity.usage("x"));
        assertEquals(new QuotaUsage(1, 5), tenant.usage("x"));
        assertEquals(new QuotaUsage(1, 5), project.usage("x"));
        assertEquals(new QuotaUsage(1, 5), branch.usage("x"));
        assertThrows(BranchQuotaExceededException.class, () -> branch.reserve("x", 1));
    }
}
