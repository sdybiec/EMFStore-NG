package com.humanfactor.emf.repository.server.lock;

import com.humanfactor.emf.repository.api.LockToken;

/**
 * Backing store for the per-project {@code sync} lock (spec §7.3, §14.8). Extracting it as an
 * SPI lets a fleet of server nodes share one lock store, so a {@code sync} lock taken on any
 * node is honored on every node — the requirement for correct locking under horizontal scale.
 *
 * <p>The default is {@link InMemoryLockStore} (single node); the shared production binding is
 * {@link JdbcLockStore} (any JDBC datasource). The store owns the atomicity of acquisition — the
 * in-memory store via a monitor, the JDBC store via a row-locked transaction — so the
 * check-then-set is safe whether one node or many are contending.
 */
public interface LockStore {

    /**
     * Atomically acquires the project's lease for {@code owner} when it is free, expired, or
     * already owned by {@code owner}, returning the new token; returns {@code null} if a live
     * lease is held by a different owner.
     */
    LockToken tryAcquire(String projectId, String owner, long leaseMillis, long now);

    /**
     * Extends the lease of a lease this caller <b>still holds</b>, returning the refreshed token, or {@code null}
     * if it has already been lost.
     *
     * <h2>Why this is not just {@code tryAcquire} with the same owner</h2>
     * {@code tryAcquire} treats {@code free/expired/self} as claimable, so calling it to "renew" would silently
     * <em>re-acquire</em> a lock this caller had already lost and someone else had since released. That is the one
     * outcome a renewal must never produce: in the window where the lock was theirs, another client may have
     * committed, so the renewer's base can be stale and its in-flight merge computed against a project it did not
     * own. Matching on the <b>token id</b> makes the difference — a renewal either continues the same tenure or
     * fails, and never begins a new one.
     */
    LockToken renew(String projectId, long tokenId, String owner, long leaseMillis, long now);

    /** Releases the lease only if the stored token id matches (a stale token is a no-op). */
    void release(String projectId, long tokenId);

    /** The currently stored lease for {@code projectId} (possibly expired), or {@code null}. */
    LockToken current(String projectId);
}
