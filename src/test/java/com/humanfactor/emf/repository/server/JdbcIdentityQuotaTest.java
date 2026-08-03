package com.humanfactor.emf.repository.server;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
}
