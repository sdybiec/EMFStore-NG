package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.IdentityQuota;
import com.humanfactor.emf.repository.server.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory identity-keyed quota (spec §13.2, §14.7): a cumulative per-identity budget on
 * commits and operations, enforced through the reserve/confirm/cancel handshake. Confirmed usage
 * accrues, cancelled reservations refund, an over-budget reservation is rejected, and concurrent
 * reservations from one identity cannot together overrun the cap.
 */
class InMemoryIdentityQuotaTest {

    @Test
    void confirmedCommitsAccrueTowardTheBudget() {
        InMemoryIdentityQuota quota = InMemoryIdentityQuota.ofMaxOperations(10);

        quota.reserve("alice", 3).confirm();
        quota.reserve("alice", 4).confirm();

        assertEquals(new QuotaUsage(2, 7), quota.usage("alice"));
        assertEquals(new QuotaUsage(0, 0), quota.usage("bob")); // budgets are per identity
    }

    @Test
    void reconfigureRetunesTheBudgetLive() {
        InMemoryIdentityQuota quota = new InMemoryIdentityQuota(2, IdentityQuota.UNLIMITED); // 2 commits
        quota.reserve("alice", 1).confirm();
        quota.reserve("alice", 1).confirm();
        assertThrows(IdentityQuotaExceededException.class, () -> quota.reserve("alice", 1)); // at the cap

        quota.reconfigure(5, IdentityQuota.UNLIMITED); // operator raises the commit cap live
        quota.reserve("alice", 1).confirm();
        assertEquals(new QuotaUsage(3, 3), quota.usage("alice"));

        quota.reconfigure(3, IdentityQuota.UNLIMITED); // lower it below current usage
        assertThrows(IdentityQuotaExceededException.class, () -> quota.reserve("alice", 1)); // no new commits
        assertEquals(new QuotaUsage(3, 3), quota.usage("alice"), "confirmed usage is untouched by a lowered cap");

        assertThrows(IllegalArgumentException.class, () -> quota.reconfigure(-2, IdentityQuota.UNLIMITED));
    }

    @Test
    void anOverBudgetReservationIsRejected() {
        InMemoryIdentityQuota quota = InMemoryIdentityQuota.ofMaxOperations(5);
        quota.reserve("alice", 4).confirm();

        IdentityQuotaExceededException ex =
                assertThrows(IdentityQuotaExceededException.class, () -> quota.reserve("alice", 2));
        assertTrue(ex.getMessage().contains("operation quota"), ex.getMessage());

        // The rejected reservation left the budget untouched — a smaller commit still fits.
        quota.reserve("alice", 1).confirm();
        assertEquals(new QuotaUsage(2, 5), quota.usage("alice"));
    }

    @Test
    void aCommitCapLimitsTheNumberOfCommits() {
        InMemoryIdentityQuota quota = InMemoryIdentityQuota.ofMaxCommits(2);
        quota.reserve("alice", 100).confirm();
        quota.reserve("alice", 100).confirm();

        IdentityQuotaExceededException ex =
                assertThrows(IdentityQuotaExceededException.class, () -> quota.reserve("alice", 1));
        assertTrue(ex.getMessage().contains("commit quota"), ex.getMessage());
    }

    @Test
    void aCancelledReservationRefundsTheBudget() {
        InMemoryIdentityQuota quota = InMemoryIdentityQuota.ofMaxOperations(5);

        IdentityQuota.Reservation held = quota.reserve("alice", 5); // reserves the whole budget
        assertThrows(IdentityQuotaExceededException.class, () -> quota.reserve("alice", 1)); // nothing left
        held.cancel(); // the commit failed → give it back

        quota.reserve("alice", 5).confirm(); // the full budget is available again
        assertEquals(new QuotaUsage(1, 5), quota.usage("alice"));
    }

    @Test
    void settlingAReservationTwiceIsANoOp() {
        InMemoryIdentityQuota quota = InMemoryIdentityQuota.ofMaxOperations(10);
        IdentityQuota.Reservation held = quota.reserve("alice", 4);
        held.confirm();
        held.confirm(); // idempotent — must not double-charge
        held.cancel();  // already settled — must not refund a confirmed commit

        assertEquals(new QuotaUsage(1, 4), quota.usage("alice"));
    }

    @Test
    void unlimitedDimensionsNeverReject() {
        InMemoryIdentityQuota quota = new InMemoryIdentityQuota(
                InMemoryIdentityQuota.UNLIMITED, InMemoryIdentityQuota.UNLIMITED);
        for (int i = 0; i < 1000; i++) {
            quota.reserve("alice", 1000).confirm();
        }
        assertEquals(new QuotaUsage(1000, 1_000_000), quota.usage("alice"));
    }

    @Test
    void concurrentReservationsCannotOverrunTheBudget() throws Exception {
        int budget = 100;
        InMemoryIdentityQuota quota = InMemoryIdentityQuota.ofMaxOperations(budget);

        int threads = 16;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger granted = new AtomicInteger();
        List<Thread> pool = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    // Each thread keeps trying to reserve 1 op until the budget is exhausted.
                    while (true) {
                        try {
                            quota.reserve("alice", 1).confirm();
                            granted.incrementAndGet();
                        } catch (IdentityQuotaExceededException over) {
                            return;
                        }
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            pool.add(t);
            t.start();
        }
        start.countDown();
        for (Thread t : pool) {
            t.join();
        }

        assertEquals(budget, granted.get(), "exactly the budget was granted — no over-count under contention");
        assertEquals(new QuotaUsage(budget, budget), quota.usage("alice"));
    }
}
