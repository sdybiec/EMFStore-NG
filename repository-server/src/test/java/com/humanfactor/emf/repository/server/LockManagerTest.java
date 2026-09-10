package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.api.LockToken;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Leased sync locks with stale-break (spec §7.3, §14.8). */
class LockManagerTest {

    /**
     * A live lease is extended in place, keeping its token id.
     *
     * <p>The id staying put is a contract, not an implementation detail: the caller releases with the token it was
     * handed at acquire, and a renewal that minted a new id would silently turn that release into a no-op and
     * leave the project locked until the lease ran out.
     */
    @Test
    void renewingExtendsTheSameTenure() {
        LockManager locks = new LockManager().withLeaseMillis(1000);
        LockToken held = locks.acquire("p", "A", 1000, 0);

        LockToken renewed = locks.renew("p", held, 500);

        assertEquals(held.id(), renewed.id(), "a renewal must continue the tenure, not start a new one");
        assertTrue(locks.heldByOther("p", "B", 1200),
                "the lease was not actually extended: B should still be locked out past the original expiry");
    }

    /**
     * A lease that has already lapsed is <b>not</b> renewable, even by its own former holder, and even when the
     * project is free again.
     *
     * <h2>Why this is the safety property and not an edge case</h2>
     * The tempting implementation of renewal is "acquire again with the same owner" — which already extends a
     * live lease, since {@code tryAcquire} treats {@code free/expired/self} as claimable. It is wrong for exactly
     * this sequence: A's lease lapses, B takes the project, <b>commits</b>, and releases. A then renews and finds
     * the project free, so a re-acquiring renewal hands it back with no sign anything happened — while A's base is
     * now stale and its in-flight merge was computed against a project it did not own.
     *
     * <p>Matching on the token id is what separates continuing a tenure from starting one. A must be refused here
     * and told to start over, which is what {@code SyncLeaseExpiredException} then reports.
     */
    @Test
    void aLapsedLeaseIsNotRenewableEvenWhenTheProjectIsFreeAgain() {
        LockManager locks = new LockManager().withLeaseMillis(1000);
        LockToken aHeld = locks.acquire("p", "A", 1000, 0);

        LockToken bHeld = locks.acquire("p", "B", 1000, 1500); // A's lease lapsed; B reclaims and works
        locks.release("p", bHeld, 1600);                       // ...and is done, so the project is free

        assertThrows(LockUnavailableException.class, () -> locks.renew("p", aHeld, 1700),
                "A renewed a lease it had already lost. The project changed hands and came back in between, so "
                        + "A's base may be stale and its merge was computed against a project it did not own — "
                        + "a renewal must continue a tenure, never resurrect one");
    }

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
