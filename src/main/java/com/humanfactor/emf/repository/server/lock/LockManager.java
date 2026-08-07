package com.humanfactor.emf.repository.server.lock;

import com.humanfactor.emf.repository.observability.PerformanceMetrics;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-project leased locks for {@code sync} (spec §7.3, §14.8). A lock has a lease; a
 * lock past its lease is automatically reclaimable by another owner (the stale-lock
 * break of §13.3/§14.8), so a dead client never blocks the project forever.
 *
 * <p>The lease lives in a pluggable {@link LockStore}: the default is single-node in memory,
 * but a fleet of server nodes shares one {@link JdbcLockStore} so a {@code sync} lock is honored
 * fleet-wide (spec §14 horizontal scale). Time is injected as {@code now} so lease behavior is
 * deterministically testable.
 */
public final class LockManager {

    /** An opaque, ownable lock lease. */
    public record LockToken(String projectId, String owner, long expiresAt, long id) {
    }

    private static final long DEFAULT_LEASE_MILLIS = 30_000;

    private final LockStore store;
    private PerformanceMetrics metrics; // optional (spec §13.3)
    private final Map<Long, Long> acquiredAt = new ConcurrentHashMap<>(); // token id → grant time, for hold-time

    public LockManager() {
        this(new InMemoryLockStore());
    }

    /** Uses a shared {@link LockStore} (e.g. {@link JdbcLockStore}) for fleet-wide locking. */
    public LockManager(LockStore store) {
        this.store = store;
    }

    /** Attaches the performance-metrics collector so acquire/release record lock behavior (spec §13.3). */
    public LockManager withMetrics(PerformanceMetrics metrics) {
        this.metrics = metrics;
        return this;
    }

    public LockToken acquire(String projectId, String owner) {
        return acquire(projectId, owner, DEFAULT_LEASE_MILLIS, System.currentTimeMillis());
    }

    public LockToken acquire(String projectId, String owner, long leaseMillis, long now) {
        // Read the prior lease before acquiring so a broken-open expired lease can be counted (§14.8).
        LockToken prior = metrics != null ? store.current(projectId) : null;
        LockToken token = store.tryAcquire(projectId, owner, leaseMillis, now);
        if (token == null) {
            if (metrics != null) metrics.recordLockRejected(); // live lease held by another (lock contention)
            LockToken holder = store.current(projectId);
            throw new LockUnavailableException(projectId, holder == null ? "unknown" : holder.owner());
        }
        if (metrics != null) {
            metrics.recordLockGranted();
            if (prior != null && prior.expiresAt() <= now && !prior.owner().equals(owner)) {
                metrics.recordLockStaleBreak(); // reclaimed a dead holder's expired lease
            }
            acquiredAt.put(token.id(), now);
        }
        return token;
    }

    public void release(String projectId, LockToken token) {
        release(projectId, token, System.currentTimeMillis());
    }

    /** Releases the lease at an explicit {@code now}, recording how long it was held (spec §13.3). */
    public void release(String projectId, LockToken token, long now) {
        store.release(projectId, token.id());
        if (metrics != null) {
            Long grantedAt = acquiredAt.remove(token.id());
            if (grantedAt != null) metrics.recordLockHoldMillis(now - grantedAt);
        }
    }

    /** Whether the project is currently locked (lease not expired) at {@code now}. */
    public boolean isHeld(String projectId, long now) {
        LockToken current = store.current(projectId);
        return current != null && current.expiresAt() > now;
    }

    /** Whether a live lock is held by someone other than {@code owner} at {@code now}. */
    public boolean heldByOther(String projectId, String owner, long now) {
        LockToken current = store.current(projectId);
        return current != null && current.expiresAt() > now && !current.owner().equals(owner);
    }
}
