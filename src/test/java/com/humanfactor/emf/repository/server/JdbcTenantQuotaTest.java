package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.quota.JdbcTenantQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.TenantQuotaExceededException;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed tenant quota (spec §13.2, §14.7): a tenant's aggregate budget is
 * enforced fleet-wide across nodes, and — crucially — it lives in its own {@code tenant_quota}
 * table, so it never collides with a {@link JdbcIdentityQuota} on the same datasource even when a
 * tenant id equals a username.
 */
class JdbcTenantQuotaTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:tenantquota-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void tenantBudgetIsSharedAcrossNodes() {
        JdbcTenantQuota nodeA = JdbcTenantQuota.ofMaxOperations(ds, 10);
        JdbcTenantQuota nodeB = JdbcTenantQuota.ofMaxOperations(ds, 10);

        nodeA.reserve("acme", 6).confirm();
        assertThrows(TenantQuotaExceededException.class, () -> nodeB.reserve("acme", 6)); // seen fleet-wide
        nodeB.reserve("acme", 4).confirm();

        assertEquals(new QuotaUsage(2, 10), nodeA.usage("acme"));
    }

    @Test
    void tenantAndIdentityQuotasDoNotCollideOnTheSameDatasource() {
        // Same datasource, same subject string "acme" — but distinct tables, distinct budgets.
        JdbcIdentityQuota identity = JdbcIdentityQuota.ofMaxOperations(ds, 5);
        JdbcTenantQuota tenant = JdbcTenantQuota.ofMaxOperations(ds, 5);

        identity.reserve("acme", 5).confirm(); // exhausts the identity budget for "acme"

        // The tenant budget for "acme" is untouched — different table.
        tenant.reserve("acme", 5).confirm();

        assertEquals(new QuotaUsage(1, 5), identity.usage("acme"));
        assertEquals(new QuotaUsage(1, 5), tenant.usage("acme"));
        assertThrows(IdentityQuotaExceededException.class, () -> identity.reserve("acme", 1));
        assertThrows(TenantQuotaExceededException.class, () -> tenant.reserve("acme", 1));
    }
}
