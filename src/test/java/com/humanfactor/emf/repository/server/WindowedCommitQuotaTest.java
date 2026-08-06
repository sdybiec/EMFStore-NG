package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.WindowedCommitQuota;
import com.humanfactor.emf.repository.server.quota.WindowedQuotaExceededException;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory time-window quota (spec §13.2, §14.7): a throughput cap that resets each window.
 * Verified with an injected clock — the budget fills within a window, refuses the overflow, then
 * refreshes when the clock crosses into the next window.
 */
class WindowedCommitQuotaTest {

    @Test
    void theBudgetRefreshesWhenTheWindowAdvances() {
        AtomicLong now = new AtomicLong(1_000);
        WindowedCommitQuota quota = new WindowedCommitQuota(
                WindowedCommitQuota.UNLIMITED, 5, 1_000, now::get); // 5 ops per 1000ms window

        quota.reserve("repo", 3).confirm();
        quota.reserve("repo", 2).confirm();            // window full: 5/5
        assertThrows(WindowedQuotaExceededException.class, () -> quota.reserve("repo", 1));
        assertEquals(new QuotaUsage(2, 5), quota.usage("repo"));

        now.addAndGet(1_000);                          // cross into the next window
        assertEquals(new QuotaUsage(0, 0), quota.usage("repo")); // fresh budget
        quota.reserve("repo", 5).confirm();            // the full allowance is available again
        assertEquals(new QuotaUsage(1, 5), quota.usage("repo"));
    }

    @Test
    void theMessageNamesTheWindow() {
        WindowedCommitQuota quota = WindowedCommitQuota.ofMaxOperationsPerWindow(2, 60_000);
        quota.reserve("repo", 2).confirm();
        WindowedQuotaExceededException ex =
                assertThrows(WindowedQuotaExceededException.class, () -> quota.reserve("repo", 1));
        assertTrue(ex.getMessage().contains("per 60000ms window"), ex.getMessage());
    }

    @Test
    void aCancelledReservationRefundsWithinTheWindow() {
        AtomicLong now = new AtomicLong(0);
        WindowedCommitQuota quota = new WindowedCommitQuota(
                WindowedCommitQuota.UNLIMITED, 3, 1_000, now::get);

        CommitQuota.Reservation held = quota.reserve("repo", 3); // reserves the whole window budget
        assertThrows(WindowedQuotaExceededException.class, () -> quota.reserve("repo", 1));
        held.cancel();                                  // the commit failed — give it back

        quota.reserve("repo", 3).confirm();
        assertEquals(new QuotaUsage(1, 3), quota.usage("repo"));
    }

    @Test
    void aReservationHeldAcrossAWindowRollDoesNotCorruptTheNewWindow() {
        AtomicLong now = new AtomicLong(0);
        WindowedCommitQuota quota = new WindowedCommitQuota(
                WindowedCommitQuota.UNLIMITED, 5, 1_000, now::get);

        CommitQuota.Reservation stale = quota.reserve("repo", 2); // reserved in window [0,1000)
        now.addAndGet(1_000);                                     // window rolls
        quota.reserve("repo", 5).confirm();                       // fills the fresh window
        stale.confirm();                                          // settles the old (orphaned) window

        // The new window is intact — its 5-op budget was fully used, and the stale confirm added nothing.
        assertEquals(new QuotaUsage(1, 5), quota.usage("repo"));
        assertThrows(WindowedQuotaExceededException.class, () -> quota.reserve("repo", 1));
    }
}
