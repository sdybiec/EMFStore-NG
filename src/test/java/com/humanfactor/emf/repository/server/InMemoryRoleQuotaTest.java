package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryRoleQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.RoleQuotaExceededException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory role-scoped quota (spec §10, §13.2, §14.7): an aggregate budget per role over the
 * same reserve/confirm/cancel contract, throwing the role-typed {@link RoleQuotaExceededException}.
 * Each role name accumulates independently.
 */
class InMemoryRoleQuotaTest {

    @Test
    void distinctRolesAccrueIndependently() {
        InMemoryRoleQuota quota = InMemoryRoleQuota.ofMaxOperations(10);
        quota.reserve("WRITER", 3).confirm();
        quota.reserve("ADMIN", 4).confirm();

        assertEquals(new QuotaUsage(1, 3), quota.usage("WRITER"));
        assertEquals(new QuotaUsage(1, 4), quota.usage("ADMIN"));
    }

    @Test
    void anOverBudgetReservationThrowsTheRoleTypedException() {
        InMemoryRoleQuota quota = InMemoryRoleQuota.ofMaxOperations(5);
        quota.reserve("WRITER", 4).confirm();

        RoleQuotaExceededException ex =
                assertThrows(RoleQuotaExceededException.class, () -> quota.reserve("WRITER", 2));
        assertTrue(ex.getMessage().contains("role 'WRITER'"), ex.getMessage());
    }

    @Test
    void aCancelledReservationRefunds() {
        InMemoryRoleQuota quota = InMemoryRoleQuota.ofMaxCommits(1);
        CommitQuota.Reservation held = quota.reserve("WRITER", 100);
        assertThrows(RoleQuotaExceededException.class, () -> quota.reserve("WRITER", 1));
        held.cancel();

        quota.reserve("WRITER", 100).confirm();
        assertEquals(new QuotaUsage(1, 100), quota.usage("WRITER"));
    }
}
