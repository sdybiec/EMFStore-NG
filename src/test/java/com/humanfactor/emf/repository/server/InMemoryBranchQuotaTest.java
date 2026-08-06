package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.BranchQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryBranchQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory branch-scoped quota (spec §13.2, §14.7): an aggregate budget over the same
 * reserve/confirm/cancel contract, keyed by a composite {@code (project, branch)} subject and
 * throwing the branch-typed {@link BranchQuotaExceededException}. Distinct branches — even with the
 * same name in different projects — accumulate independently.
 */
class InMemoryBranchQuotaTest {

    @Test
    void distinctBranchKeysAccrueIndependently() {
        InMemoryBranchQuota quota = InMemoryBranchQuota.ofMaxOperations(10);
        quota.reserve("proj/trunk", 3).confirm();
        quota.reserve("proj/feature", 4).confirm();
        quota.reserve("other/trunk", 5).confirm(); // same branch name, different project

        assertEquals(new QuotaUsage(1, 3), quota.usage("proj/trunk"));
        assertEquals(new QuotaUsage(1, 4), quota.usage("proj/feature"));
        assertEquals(new QuotaUsage(1, 5), quota.usage("other/trunk"));
    }

    @Test
    void anOverBudgetReservationThrowsTheBranchTypedException() {
        InMemoryBranchQuota quota = InMemoryBranchQuota.ofMaxOperations(5);
        quota.reserve("proj/trunk", 4).confirm();

        BranchQuotaExceededException ex =
                assertThrows(BranchQuotaExceededException.class, () -> quota.reserve("proj/trunk", 2));
        assertTrue(ex.getMessage().contains("branch 'proj/trunk'"), ex.getMessage());
    }

    @Test
    void aCancelledReservationRefunds() {
        InMemoryBranchQuota quota = InMemoryBranchQuota.ofMaxCommits(1);
        CommitQuota.Reservation held = quota.reserve("proj/trunk", 100);
        assertThrows(BranchQuotaExceededException.class, () -> quota.reserve("proj/trunk", 1));
        held.cancel();

        quota.reserve("proj/trunk", 100).confirm();
        assertEquals(new QuotaUsage(1, 100), quota.usage("proj/trunk"));
    }
}
