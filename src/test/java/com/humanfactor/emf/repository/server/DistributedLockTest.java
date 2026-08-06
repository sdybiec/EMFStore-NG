package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.lock.JdbcLockStore;
import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.server.lock.LockStore;
import com.humanfactor.emf.repository.server.lock.LockUnavailableException;
import com.humanfactor.emf.repository.server.lock.LockManager.LockToken;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Distributed sync locking (spec §7.3, §14.8): two {@link LockManager}s standing in for two
 * stateless server nodes share one {@link JdbcLockStore} (an H2 database). A lock taken on one
 * node is honored on the other — held, released, re-acquired, and expiry-reclaimed across nodes.
 */
class DistributedLockTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private LockManager nodeA;
    private LockManager nodeB;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:locks-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        LockStore shared = new JdbcLockStore(ds); // one store, two "nodes"
        nodeA = new LockManager(shared);
        nodeB = new LockManager(shared);
    }

    @Test
    void aLockHeldOnOneNodeBlocksAnother() {
        nodeA.acquire("proj", "alice", 1000, 0);

        assertThrows(LockUnavailableException.class, () -> nodeB.acquire("proj", "bob", 1000, 100));
        assertTrue(nodeB.heldByOther("proj", "bob", 100));
        assertFalse(nodeB.heldByOther("proj", "alice", 100)); // the holder itself is not "other"
    }

    @Test
    void releaseOnEitherNodeFreesTheLock() {
        LockToken token = nodeA.acquire("proj", "alice", 1000, 0);

        nodeB.release("proj", token); // the token travels between nodes; release works cross-node
        assertDoesNotThrow(() -> nodeB.acquire("proj", "bob", 1000, 100));
    }

    @Test
    void anExpiredLeaseIsReclaimableOnAnotherNode() {
        nodeA.acquire("proj", "alice", 1000, 0); // expires at 1000
        assertFalse(nodeB.isHeld("proj", 1500));
        assertDoesNotThrow(() -> nodeB.acquire("proj", "bob", 1000, 1500)); // stale-break across nodes
    }

    @Test
    void theSameOwnerCanReacquireAcrossNodes() {
        nodeA.acquire("proj", "alice", 1000, 0);
        assertDoesNotThrow(() -> nodeB.acquire("proj", "alice", 1000, 500)); // same owner extends the lease
        assertTrue(nodeA.heldByOther("proj", "bob", 600));                    // still locked against others
    }

    @Test
    void aReacquireAcrossNodesMintsaFreshTokenNotaDedupedOne() {
        // Fleet-wide, a retried acquire by the same owner is NOT deduplicated to the first lease token: node B
        // re-claims under the shared SELECT … FOR UPDATE row lock and mints a fresh, refreshed lease. Owner
        // re-entrancy, serialized across nodes — not a token dedup.
        LockToken first = nodeA.acquire("proj", "alice", 1000, 0);
        LockToken retry = nodeB.acquire("proj", "alice", 1000, 100); // the retry lands on another node

        assertNotEquals(first.id(), retry.id(), "each acquire mints a fresh token id, not a deduped one");
        assertTrue(retry.expiresAt() > first.expiresAt(), "the lease is refreshed on re-acquire");
        // Random 64-bit ids mean the superseded token cannot free the newer lease from any node.
        nodeA.release("proj", first);
        assertTrue(nodeB.isHeld("proj", 200), "a superseded token must not free the live lease");
        assertDoesNotThrow(() -> nodeB.release("proj", retry)); // the current token frees it
    }

    @Test
    void aStaleTokenDoesNotReleaseANewerLease() {
        LockToken stale = nodeA.acquire("proj", "alice", 1000, 0);
        nodeA.release("proj", stale);                       // alice releases
        LockToken fresh = nodeB.acquire("proj", "bob", 1000, 100); // bob now holds it

        nodeA.release("proj", stale); // alice's old token must NOT release bob's newer lease
        assertTrue(nodeB.heldByOther("proj", "alice", 200));
        assertDoesNotThrow(() -> nodeB.release("proj", fresh)); // the real holder can release
    }
}
