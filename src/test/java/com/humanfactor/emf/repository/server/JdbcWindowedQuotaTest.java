package com.humanfactor.emf.repository.server;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
        JdbcWindowedQuota nodeA = new JdbcWindowedQuota(ds, JdbcWindowedQuota.UNLIMITED, 5, 1_000, now::get);
        JdbcWindowedQuota nodeB = new JdbcWindowedQuota(ds, JdbcWindowedQuota.UNLIMITED, 5, 1_000, now::get);

        nodeA.reserve("repo", 3).confirm();
        // A different node sees the window usage and refuses what would overrun the shared budget.
        assertThrows(WindowedQuotaExceededException.class, () -> nodeB.reserve("repo", 3));
        nodeB.reserve("repo", 2).confirm(); // 5/5 for the window

        now.addAndGet(1_000); // both nodes cross into the next window
        nodeB.reserve("repo", 5).confirm(); // fresh budget, fleet-wide
        assertEquals(new QuotaUsage(1, 5), nodeA.usage("repo"));
    }

    @Test
    void aReservationSettledAfterAWindowRollIsANoOp() {
        AtomicLong now = new AtomicLong(0);
        JdbcWindowedQuota quota = new JdbcWindowedQuota(ds, JdbcWindowedQuota.UNLIMITED, 5, 1_000, now::get);

        CommitQuota.Reservation stale = quota.reserve("repo", 2); // window [0,1000)
        now.addAndGet(1_000);
        quota.reserve("repo", 5).confirm(); // fresh window filled
        stale.confirm(); // gated on the old window_start → matches no row, no corruption

        assertEquals(new QuotaUsage(1, 5), quota.usage("repo"));
        assertThrows(WindowedQuotaExceededException.class, () -> quota.reserve("repo", 1));
    }
}
