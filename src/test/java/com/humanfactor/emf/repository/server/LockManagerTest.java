package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.server.lock.LockUnavailableException;
import com.humanfactor.emf.repository.server.lock.LockManager.LockToken;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Leased sync locks with stale-break (spec §7.3, §14.8). */
class LockManagerTest {

    @Test
    void secondOwnerIsBlockedWhileLeaseIsLive() {
        LockManager locks = new LockManager();
        locks.acquire("p", "A", 1000, 0);
        assertThrows(LockUnavailableException.class, () -> locks.acquire("p", "B", 1000, 100));
    }

    @Test
    void releaseFreesTheLock() {
        LockManager locks = new LockManager();
        LockToken a = locks.acquire("p", "A", 1000, 0);
        locks.release("p", a);
        assertDoesNotThrow(() -> locks.acquire("p", "B", 1000, 10));
    }

    @Test
    void expiredLeaseIsReclaimableByAnotherOwner() {
        LockManager locks = new LockManager();
        locks.acquire("p", "A", 1000, 0);
        assertFalse(locks.isHeld("p", 2000), "lease should be expired at t=2000");
        assertDoesNotThrow(() -> locks.acquire("p", "B", 1000, 2000),
                "an expired lease is a stale lock and may be broken");
    }

    @Test
    void sameOwnerReacquireIsIdempotentAndYieldsaFreshLease() {
        // A lost-ack acquire retried by the same owner must succeed (owner re-entrancy), not block — so the
        // sync lock is safe under retry without an idempotency token. The lease token itself does not dedup:
        // each acquire mints a fresh one and refreshes the expiry.
        LockManager locks = new LockManager();
        LockToken first = locks.acquire("p", "A", 1000, 0);
        LockToken retry = locks.acquire("p", "A", 1000, 100); // same owner re-acquires (the retry)

        assertNotEquals(first.id(), retry.id(), "each acquire mints a fresh lease token, not a deduped one");
        assertTrue(retry.expiresAt() > first.expiresAt(), "the lease is refreshed on re-acquire");

        // The current token frees the lock; releasing the stale first token is a no-op (its id no longer matches).
        locks.release("p", first);
        assertTrue(locks.isHeld("p", 200), "releasing a superseded token must not free the live lease");
        locks.release("p", retry);
        assertFalse(locks.isHeld("p", 200), "releasing the current token frees it");
    }

    @Test
    void heldByOtherDistinguishesOwner() {
        LockManager locks = new LockManager();
        locks.acquire("p", "A", 1000, 0);
        assertTrue(locks.heldByOther("p", "B", 100));
        assertFalse(locks.heldByOther("p", "A", 100)); // the holder itself
    }
}
