package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.quota.JdbcProjectQuota;
import com.humanfactor.emf.repository.server.quota.JdbcTenantQuota;
import com.humanfactor.emf.repository.server.quota.ProjectQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed project quota (spec §13.2, §14.7): a project's budget is enforced
 * fleet-wide across nodes, and lives in its own {@code project_quota} table so it never collides
 * with the identity or tenant quotas on the same datasource even when the keys are equal.
 */
class JdbcProjectQuotaTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:projectquota-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void projectBudgetIsSharedAcrossNodes() {
        JdbcProjectQuota nodeA = JdbcProjectQuota.ofMaxOperations(ds, 10);
        JdbcProjectQuota nodeB = JdbcProjectQuota.ofMaxOperations(ds, 10);

        nodeA.reserve("alpha", 6).confirm();
        assertThrows(ProjectQuotaExceededException.class, () -> nodeB.reserve("alpha", 6)); // seen fleet-wide
        nodeB.reserve("alpha", 4).confirm();

        assertEquals(new QuotaUsage(2, 10), nodeA.usage("alpha"));
    }

    @Test
    void projectIdentityAndTenantQuotasDoNotCollideOnTheSameDatasource() {
        // Same datasource, same subject string "alpha" — three distinct tables, three budgets.
        JdbcIdentityQuota identity = JdbcIdentityQuota.ofMaxOperations(ds, 5);
        JdbcTenantQuota tenant = JdbcTenantQuota.ofMaxOperations(ds, 5);
        JdbcProjectQuota project = JdbcProjectQuota.ofMaxOperations(ds, 5);

        identity.reserve("alpha", 5).confirm();
        tenant.reserve("alpha", 5).confirm();
        project.reserve("alpha", 5).confirm();

        assertEquals(new QuotaUsage(1, 5), identity.usage("alpha"));
        assertEquals(new QuotaUsage(1, 5), tenant.usage("alpha"));
        assertEquals(new QuotaUsage(1, 5), project.usage("alpha"));
        assertThrows(ProjectQuotaExceededException.class, () -> project.reserve("alpha", 1));
    }
}
