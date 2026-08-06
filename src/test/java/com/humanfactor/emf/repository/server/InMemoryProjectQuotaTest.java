package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryProjectQuota;
import com.humanfactor.emf.repository.server.quota.ProjectQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory project-scoped quota (spec §13.2, §14.7): an aggregate per-project budget over the
 * same reserve/confirm/cancel contract as the identity and tenant quotas, but throwing the
 * project-typed {@link ProjectQuotaExceededException}. A commit-count cap bounds a project's
 * history length.
 */
class InMemoryProjectQuotaTest {

    @Test
    void confirmedUsageAccruesPerProject() {
        InMemoryProjectQuota quota = InMemoryProjectQuota.ofMaxOperations(10);
        quota.reserve("alpha", 3).confirm();
        quota.reserve("alpha", 4).confirm();

        assertEquals(new QuotaUsage(2, 7), quota.usage("alpha"));
        assertEquals(new QuotaUsage(0, 0), quota.usage("beta")); // budgets are per project
    }

    @Test
    void aCommitCapBoundsHistoryLength() {
        InMemoryProjectQuota quota = InMemoryProjectQuota.ofMaxCommits(2);
        quota.reserve("alpha", 50).confirm();
        quota.reserve("alpha", 50).confirm();

        ProjectQuotaExceededException ex =
                assertThrows(ProjectQuotaExceededException.class, () -> quota.reserve("alpha", 1));
        assertTrue(ex.getMessage().contains("project 'alpha'"), ex.getMessage());
    }

    @Test
    void aCancelledReservationRefunds() {
        InMemoryProjectQuota quota = InMemoryProjectQuota.ofMaxOperations(5);
        CommitQuota.Reservation held = quota.reserve("alpha", 5);
        assertThrows(ProjectQuotaExceededException.class, () -> quota.reserve("alpha", 1));
        held.cancel();

        quota.reserve("alpha", 5).confirm();
        assertEquals(new QuotaUsage(1, 5), quota.usage("alpha"));
    }
}
