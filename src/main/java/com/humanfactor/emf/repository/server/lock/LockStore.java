package com.humanfactor.emf.repository.server.lock;

import com.humanfactor.emf.repository.server.lock.LockManager.LockToken;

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

    /** Releases the lease only if the stored token id matches (a stale token is a no-op). */
    void release(String projectId, long tokenId);

    /** The currently stored lease for {@code projectId} (possibly expired), or {@code null}. */
    LockToken current(String projectId);
}
