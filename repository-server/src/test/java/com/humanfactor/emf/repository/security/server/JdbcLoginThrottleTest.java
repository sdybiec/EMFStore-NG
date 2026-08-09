package com.humanfactor.emf.repository.security.server;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared, database-backed failed-login throttle (spec §10, §14.7; ADR&nbsp;0003 Phase&nbsp;3): backoff
 * behaves like the in-memory throttle, and — the reason it exists — failures counted on one node lock the
 * account on every node, so an attacker cannot reset the backoff by rotating nodes.
 */
class JdbcLoginThrottleTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;
    private AtomicLong clock;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:throttle-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        clock = new AtomicLong(0);
    }

    private JdbcLoginThrottle node() {
        return new JdbcLoginThrottle(ds, 3, 1_000, 8_000, clock::get);
    }

    @Test
    void locksAtTheThresholdAndFreesAfterTheWindow() {
        JdbcLoginThrottle throttle = node();
        throttle.recordFailure("u");
        throttle.recordFailure("u");
        assertFalse(throttle.isLocked("u"), "below the threshold");

        throttle.recordFailure("u"); // third → locked for the base window (1000ms)
        assertTrue(throttle.isLocked("u"));
        clock.set(999);
        assertTrue(throttle.isLocked("u"));
        clock.set(1_000);
        assertFalse(throttle.isLocked("u"), "the window has elapsed");
    }

    @Test
    void failuresCountedOnOneNodeLockTheAccountOnAnother() {
        JdbcLoginThrottle nodeA = node();
        JdbcLoginThrottle nodeB = node(); // a second node over the SAME datasource

        nodeA.recordFailure("u");
        nodeA.recordFailure("u");
        nodeB.recordFailure("u"); // the third failure lands on node B — shared count reaches the threshold

        assertTrue(nodeA.isLocked("u"), "node A sees the lock node B's failure triggered");
        assertTrue(nodeB.isLocked("u"));
    }

    @Test
    void aSuccessResetsTheSharedCount() {
        JdbcLoginThrottle nodeA = node();
        JdbcLoginThrottle nodeB = node();

        nodeA.recordFailure("u");
        nodeA.recordFailure("u");
        nodeA.recordFailure("u");
        assertTrue(nodeB.isLocked("u"));

        clock.set(1_000);
        nodeB.recordSuccess("u");            // a success on node B clears the shared row…
        nodeA.recordFailure("u");            // …so node A's next failure restarts below the threshold
        assertFalse(nodeA.isLocked("u"));
    }
}
