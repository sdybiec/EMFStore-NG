package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.snapshot.JdbcSnapshotPolicy;
import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Verifies {@link JdbcSnapshotPolicy} against H2 (design note admin-operator-ui follow-on): overrides are
 * fleet-durable (a second node reads what the first set), clear reverts to the default, and the read cache
 * refreshes across nodes within its TTL.
 */
class JdbcSnapshotPolicyTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource sharedDb() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:snap-policy-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    @Test
    void overrideIsDurableAcrossNodes() {
        JdbcDataSource ds = sharedDb();
        JdbcSnapshotPolicy nodeA = new JdbcSnapshotPolicy(ds, 5);
        nodeA.setInterval("hot", 2);

        // A second node over the same datastore sees the override — future commits there honor it too.
        JdbcSnapshotPolicy nodeB = new JdbcSnapshotPolicy(ds, 5);
        assertEquals(2, nodeB.intervalFor("hot"));
        assertEquals(2, nodeB.overrideFor("hot"));
        assertEquals(5, nodeB.intervalFor("cool"), "a project with no override uses the default");
        assertNull(nodeB.overrideFor("cool"));
    }

    @Test
    void clearRevertsToTheDefault() {
        JdbcDataSource ds = sharedDb();
        JdbcSnapshotPolicy policy = new JdbcSnapshotPolicy(ds, 5);
        policy.setInterval("hot", 2);
        assertEquals(2, policy.overrideFor("hot"));
        policy.clear("hot");
        assertNull(policy.overrideFor("hot"));
        assertEquals(5, policy.intervalFor("hot"));
    }

    @Test
    void theReadCacheRefreshesAcrossNodesWithinTheTtl() {
        JdbcDataSource ds = sharedDb();
        AtomicLong nowA = new AtomicLong(0);
        AtomicLong nowB = new AtomicLong(0);
        JdbcSnapshotPolicy nodeA = new JdbcSnapshotPolicy(ds, 5, 1_000, nowA::get);
        JdbcSnapshotPolicy nodeB = new JdbcSnapshotPolicy(ds, 5, 1_000, nowB::get);

        assertEquals(5, nodeB.intervalFor("hot")); // B caches the default (no override yet)
        nodeA.setInterval("hot", 2);                // A sets it on the shared store

        // B still serves its cached default until the entry expires...
        assertEquals(5, nodeB.intervalFor("hot"));
        // ...then, past the TTL, B re-reads and picks up A's override.
        nowB.set(2_000);
        assertEquals(2, nodeB.intervalFor("hot"));
    }
}
