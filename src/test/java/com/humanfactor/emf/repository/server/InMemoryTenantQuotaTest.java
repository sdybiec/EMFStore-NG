package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryTenantQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.TenantQuotaExceededException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory tenant-scoped quota (spec §13.2, §14.7): an aggregate per-tenant budget over the
 * same reserve/confirm/cancel contract as the identity quota, but throwing the tenant-typed
 * {@link TenantQuotaExceededException} so an overrun is distinguishable from a per-identity one.
 */
class InMemoryTenantQuotaTest {

    @Test
    void confirmedUsageAccruesPerTenant() {
        InMemoryTenantQuota quota = InMemoryTenantQuota.ofMaxOperations(10);
        quota.reserve("acme", 3).confirm();
        quota.reserve("acme", 4).confirm();

        assertEquals(new QuotaUsage(2, 7), quota.usage("acme"));
        assertEquals(new QuotaUsage(0, 0), quota.usage("globex")); // budgets are per tenant
    }

    @Test
    void anOverBudgetReservationThrowsTheTenantTypedException() {
        InMemoryTenantQuota quota = InMemoryTenantQuota.ofMaxOperations(5);
        quota.reserve("acme", 4).confirm();

        TenantQuotaExceededException ex =
                assertThrows(TenantQuotaExceededException.class, () -> quota.reserve("acme", 2));
        assertTrue(ex.getMessage().contains("tenant 'acme'"), ex.getMessage()); // names the scope + tenant
    }

    @Test
    void aCancelledReservationRefunds() {
        InMemoryTenantQuota quota = InMemoryTenantQuota.ofMaxCommits(1);
        CommitQuota.Reservation held = quota.reserve("acme", 100);
        assertThrows(TenantQuotaExceededException.class, () -> quota.reserve("acme", 1)); // cap is 1 commit
        held.cancel();

        quota.reserve("acme", 100).confirm(); // the single commit slot is free again
        assertEquals(new QuotaUsage(1, 100), quota.usage("acme"));
    }
}
