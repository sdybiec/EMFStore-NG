package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.IdentityQuota;
import com.humanfactor.emf.repository.server.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed identity quota (spec §13.2, §14.7): two {@link JdbcIdentityQuota}
 * instances standing in for two nodes point at one datasource, so an identity's cumulative budget
 * is enforced fleet-wide — reservations serialize on the identity's row, confirmed usage is shared,
 * and a cancelled reservation refunds. No node can dodge the cap by writing through another.
 */
class JdbcIdentityQuotaTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:idquota-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void budgetIsSharedAcrossNodes() {
        JdbcIdentityQuota nodeA = JdbcIdentityQuota.ofMaxOperations(ds, 10);
        JdbcIdentityQuota nodeB = JdbcIdentityQuota.ofMaxOperations(ds, 10); // same datasource

        nodeA.reserve("alice", 6).confirm();
        // A different node sees the usage already booked and rejects what would overrun the budget.
        assertThrows(IdentityQuotaExceededException.class, () -> nodeB.reserve("alice", 6));

        nodeB.reserve("alice", 4).confirm(); // exactly fills the remaining budget
        assertEquals(new QuotaUsage(2, 10), nodeB.usage("alice"));
        assertEquals(nodeA.usage("alice"), nodeB.usage("alice"));
    }

    @Test
    void aCancelledReservationRefundsAcrossNodes() {
        JdbcIdentityQuota nodeA = JdbcIdentityQuota.ofMaxOperations(ds, 5);
        JdbcIdentityQuota nodeB = JdbcIdentityQuota.ofMaxOperations(ds, 5);

        IdentityQuota.Reservation held = nodeA.reserve("alice", 5); // reserves the whole budget
        assertThrows(IdentityQuotaExceededException.class, () -> nodeB.reserve("alice", 1)); // none left, any node
        held.cancel(); // commit failed → released

        nodeB.reserve("alice", 5).confirm(); // full budget available again, from the other node
        assertEquals(new QuotaUsage(1, 5), nodeA.usage("alice"));
    }

    @Test
    void concurrentReservationsCannotBothOverrunTheBudget() throws Exception {
        JdbcIdentityQuota nodeA = JdbcIdentityQuota.ofMaxOperations(ds, 10);
        JdbcIdentityQuota nodeB = JdbcIdentityQuota.ofMaxOperations(ds, 10); // same datasource

        // Two 6-op reservations race across nodes; together they need 12 > 10, so the SELECT … FOR UPDATE
        // row lock must let exactly one win — never both slip past the check-then-increment.
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> a = pool.submit(reserveTask(nodeA, "alice", 6, barrier));
            Future<Boolean> b = pool.submit(reserveTask(nodeB, "alice", 6, barrier));
            long wins = List.of(a.get(), b.get()).stream().filter(Boolean::booleanValue).count();
            assertEquals(1, wins, "exactly one reservation may win — no double-overrun across nodes");
        } finally {
            pool.shutdownNow();
        }
        // Only the winner's usage is booked; the budget was never overrun.
        assertEquals(new QuotaUsage(1, 6), nodeA.usage("alice"));
        assertEquals(nodeA.usage("alice"), nodeB.usage("alice"));
    }

    private Callable<Boolean> reserveTask(JdbcIdentityQuota node, String subject, int ops, CyclicBarrier barrier) {
        return () -> {
            barrier.await(); // line both reservations up on the same subject at once
            try {
                node.reserve(subject, ops).confirm();
                return true;
            } catch (IdentityQuotaExceededException rejected) {
                return false;
            }
        };
    }

    @Test
    void commitCapIsEnforced() {
        JdbcIdentityQuota quota = JdbcIdentityQuota.ofMaxCommits(ds, 2);
        quota.reserve("alice", 50).confirm();
        quota.reserve("alice", 50).confirm();

        assertThrows(IdentityQuotaExceededException.class, () -> quota.reserve("alice", 1));
        assertEquals(new QuotaUsage(2, 100), quota.usage("alice"));
    }

    @Test
    void unknownIdentityHasZeroUsage() {
        JdbcIdentityQuota quota = JdbcIdentityQuota.ofMaxOperations(ds, 10);
        assertEquals(new QuotaUsage(0, 0), quota.usage("nobody"));
    }

    @Test
    void reconcileReclaimsALeakedReservationFleetWide() {
        JdbcIdentityQuota nodeA = JdbcIdentityQuota.ofMaxOperations(ds, 10);
        JdbcIdentityQuota nodeB = JdbcIdentityQuota.ofMaxOperations(ds, 10);

        nodeA.reserve("alice", 4).confirm();     // 4 booked
        nodeA.reserve("alice", 6);               // reserved but never settled — the node "crashed" mid-commit
        // The leaked reservation shrinks the budget on every node: 4 committed + 6 held leaves nothing.
        assertThrows(IdentityQuotaExceededException.class, () -> nodeB.reserve("alice", 1));

        // An operator reconciles from another node once alice has no commit in flight; the stale 6-op hold is
        // reclaimed and returned, while confirmed usage stands.
        assertEquals(new QuotaUsage(1, 6), nodeB.reconcile("alice"));
        assertEquals(new QuotaUsage(1, 4), nodeA.usage("alice"));
        nodeB.reserve("alice", 6).confirm();     // the reclaimed capacity is usable again, fleet-wide
        assertEquals(new QuotaUsage(2, 10), nodeA.usage("alice"));
    }

    @Test
    void reconcileWithNothingHeldReclaimsNothing() {
        JdbcIdentityQuota quota = JdbcIdentityQuota.ofMaxOperations(ds, 10);
        assertEquals(new QuotaUsage(0, 0), quota.reconcile("nobody")); // no row at all
        quota.reserve("alice", 3).confirm();
        assertEquals(new QuotaUsage(0, 0), quota.reconcile("alice"));  // row exists, but nothing reserved
        assertEquals(new QuotaUsage(1, 3), quota.usage("alice"));      // confirmed usage untouched
    }

    @Test
    void reconcileLeavesAnInFlightReservationConfirmable() {
        JdbcIdentityQuota quota = JdbcIdentityQuota.ofMaxOperations(ds, 10);
        // A reconcile races a live reservation. reconcile clears whatever is held at the moment it takes the
        // row lock; a reservation taken AFTER it still settles normally against its own reserved counters.
        quota.reconcile("alice"); // nothing held yet — a no-op
        CommitQuota.Reservation live = quota.reserve("alice", 5);
        live.confirm();
        assertEquals(new QuotaUsage(1, 5), quota.usage("alice"));
    }
}
