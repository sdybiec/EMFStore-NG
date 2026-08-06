package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.JdbcWindowedQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.quota.WindowedQuotaExceededException;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed time-window quota (spec §13.2, §14.7): a windowed throughput ceiling
 * enforced fleet-wide — every node draws down one "N per window" budget that resets when the window
 * advances. Verified across two nodes with an injected clock.
 */
class JdbcWindowedQuotaTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:windowquota-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void oneWindowBudgetIsSharedAcrossNodesAndResets() {
        AtomicLong now = new AtomicLong(0);
        JdbcWindowedQuota nodeA = new JdbcWindowedQuota(ds, JdbcWindowedQuota.UNLIMITED, 5, 1_000, c -> now.get());
        JdbcWindowedQuota nodeB = new JdbcWindowedQuota(ds, JdbcWindowedQuota.UNLIMITED, 5, 1_000, c -> now.get());

        nodeA.reserve("repo", 3).confirm();
        // A different node sees the window usage and refuses what would overrun the shared budget.
        assertThrows(WindowedQuotaExceededException.class, () -> nodeB.reserve("repo", 3));
        nodeB.reserve("repo", 2).confirm(); // 5/5 for the window

        now.addAndGet(1_000); // both nodes cross into the next window
        nodeB.reserve("repo", 5).confirm(); // fresh budget, fleet-wide
        assertEquals(new QuotaUsage(1, 5), nodeA.usage("repo"));
    }

    @Test
    void theDefaultClockIsTheSharedDatabaseClock() {
        // No injected clock: both nodes read time from the one database (SELECT CURRENT_TIMESTAMP), so the
        // window budget is enforced fleet-wide without depending on either node's wall clock. A long window
        // keeps the assertion independent of real elapsed time.
        JdbcWindowedQuota nodeA = JdbcWindowedQuota.ofMaxOperationsPerWindow(ds, 5, 3_600_000);
        JdbcWindowedQuota nodeB = JdbcWindowedQuota.ofMaxOperationsPerWindow(ds, 5, 3_600_000);

        nodeA.reserve("repo", 3).confirm();
        assertThrows(WindowedQuotaExceededException.class, () -> nodeB.reserve("repo", 3)); // 3+3 > 5
        nodeB.reserve("repo", 2).confirm();
        assertEquals(new QuotaUsage(2, 5), nodeA.usage("repo"));
        assertEquals(nodeA.usage("repo"), nodeB.usage("repo"));
    }

    @Test
    void concurrentReservationsCannotBothOverrunTheWindow() throws Exception {
        AtomicLong now = new AtomicLong(0);
        JdbcWindowedQuota nodeA = new JdbcWindowedQuota(ds, JdbcWindowedQuota.UNLIMITED, 5, 1_000, c -> now.get());
        JdbcWindowedQuota nodeB = new JdbcWindowedQuota(ds, JdbcWindowedQuota.UNLIMITED, 5, 1_000, c -> now.get());

        // Two 3-op reservations race in the same window; together they need 6 > 5, so the SELECT … FOR UPDATE
        // row lock (which also gates the window rollover) must let exactly one win.
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> a = pool.submit(reserveTask(nodeA, "repo", 3, barrier));
            Future<Boolean> b = pool.submit(reserveTask(nodeB, "repo", 3, barrier));
            long wins = List.of(a.get(), b.get()).stream().filter(Boolean::booleanValue).count();
            assertEquals(1, wins, "exactly one reservation may win in the window — no double-overrun across nodes");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(new QuotaUsage(1, 3), nodeA.usage("repo"));
        assertEquals(nodeA.usage("repo"), nodeB.usage("repo"));
    }

    private Callable<Boolean> reserveTask(JdbcWindowedQuota node, String subject, int ops, CyclicBarrier barrier) {
        return () -> {
            barrier.await(); // line both reservations up in the same window at once
            try {
                node.reserve(subject, ops).confirm();
                return true;
            } catch (WindowedQuotaExceededException rejected) {
                return false;
            }
        };
    }

    @Test
    void aReservationSettledAfterAWindowRollIsANoOp() {
        AtomicLong now = new AtomicLong(0);
        JdbcWindowedQuota quota = new JdbcWindowedQuota(ds, JdbcWindowedQuota.UNLIMITED, 5, 1_000, c -> now.get());

        CommitQuota.Reservation stale = quota.reserve("repo", 2); // window [0,1000)
        now.addAndGet(1_000);
        quota.reserve("repo", 5).confirm(); // fresh window filled
        stale.confirm(); // gated on the old window_start → matches no row, no corruption

        assertEquals(new QuotaUsage(1, 5), quota.usage("repo"));
        assertThrows(WindowedQuotaExceededException.class, () -> quota.reserve("repo", 1));
    }
}
