package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.JdbcBranchQuota;
import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.quota.JdbcProjectQuota;
import com.humanfactor.emf.repository.server.quota.JdbcRoleQuota;
import com.humanfactor.emf.repository.server.quota.JdbcTenantQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.RoleQuotaExceededException;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed role quota (spec §10, §13.2, §14.7): a role's budget is enforced
 * fleet-wide across nodes, and lives in its own {@code role_quota} table so all five quota scopes
 * coexist on one datasource — even when every key string is equal.
 */
class JdbcRoleQuotaTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:rolequota-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void roleBudgetIsSharedAcrossNodes() {
        JdbcRoleQuota nodeA = JdbcRoleQuota.ofMaxOperations(ds, 10);
        JdbcRoleQuota nodeB = JdbcRoleQuota.ofMaxOperations(ds, 10);

        nodeA.reserve("WRITER", 6).confirm();
        assertThrows(RoleQuotaExceededException.class, () -> nodeB.reserve("WRITER", 6)); // seen fleet-wide
        nodeB.reserve("WRITER", 4).confirm();

        assertEquals(new QuotaUsage(2, 10), nodeA.usage("WRITER"));
    }

    @Test
    void allFiveQuotaScopesCoexistOnOneDatasource() {
        // Same datasource, same key string "x" — five distinct tables, five independent budgets.
        JdbcIdentityQuota identity = JdbcIdentityQuota.ofMaxOperations(ds, 5);
        JdbcTenantQuota tenant = JdbcTenantQuota.ofMaxOperations(ds, 5);
        JdbcProjectQuota project = JdbcProjectQuota.ofMaxOperations(ds, 5);
        JdbcBranchQuota branch = JdbcBranchQuota.ofMaxOperations(ds, 5);
        JdbcRoleQuota role = JdbcRoleQuota.ofMaxOperations(ds, 5);

        identity.reserve("x", 5).confirm();
        tenant.reserve("x", 5).confirm();
        project.reserve("x", 5).confirm();
        branch.reserve("x", 5).confirm();
        role.reserve("x", 5).confirm();

        assertEquals(new QuotaUsage(1, 5), identity.usage("x"));
        assertEquals(new QuotaUsage(1, 5), tenant.usage("x"));
        assertEquals(new QuotaUsage(1, 5), project.usage("x"));
        assertEquals(new QuotaUsage(1, 5), branch.usage("x"));
        assertEquals(new QuotaUsage(1, 5), role.usage("x"));
        assertThrows(RoleQuotaExceededException.class, () -> role.reserve("x", 1));
    }
}
