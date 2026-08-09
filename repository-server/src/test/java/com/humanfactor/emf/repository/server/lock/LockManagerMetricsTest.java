package com.humanfactor.emf.repository.server.lock;

import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.LockUnavailableException;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The sync-lock metrics slice (spec §13.3): grant/reject counts, hold time, and stale-lock breaks. */
class LockManagerMetricsTest {

    @Test void grantedRejectedAndHoldAreRecorded() {
        PerformanceMetrics m = new PerformanceMetrics();
        LockManager locks = new LockManager().withMetrics(m);

        LockToken alice = locks.acquire("proj", "alice", 30_000, 1_000);
        assertEquals(1, m.lockAcquiresGranted());

        // A live lease held by another owner is refused (the "wait"/contention signal).
        assertThrows(LockUnavailableException.class,
                () -> locks.acquire("proj", "bob", 30_000, 2_000));
        assertEquals(1, m.lockAcquiresRejected());
        assertEquals(0, m.lockStaleBreaks());
        assertEquals(0.5, m.lockContentionRatio()); // 1 rejected of 2 attempts

        // Held from t=1000 to t=6000 → 5 seconds.
        locks.release("proj", alice, 6_000);
        assertEquals(1, m.lockHoldSeconds().count());
        assertEquals(5.0, m.lockHoldSeconds().sum());
    }

    @Test void reclaimingAnExpiredLeaseCountsAsAStaleBreak() {
        PerformanceMetrics m = new PerformanceMetrics();
        LockManager locks = new LockManager().withMetrics(m);

        locks.acquire("proj", "dave", 1_000, 0);          // expires at t=1000, dave then crashes
        LockToken eve = locks.acquire("proj", "eve", 1_000, 1_500); // reclaims the dead lease

        assertEquals(2, m.lockAcquiresGranted());
        assertEquals(0, m.lockAcquiresRejected());
        assertEquals(1, m.lockStaleBreaks());
        assertEquals("eve", eve.owner());
    }

    @Test void reacquiringOwnLeaseIsNotAStaleBreak() {
        PerformanceMetrics m = new PerformanceMetrics();
        LockManager locks = new LockManager().withMetrics(m);

        locks.acquire("proj", "carol", 1_000, 0);
        locks.acquire("proj", "carol", 1_000, 1_500); // same owner renewing, not a break

        assertEquals(2, m.lockAcquiresGranted());
        assertEquals(0, m.lockStaleBreaks());
    }
}
