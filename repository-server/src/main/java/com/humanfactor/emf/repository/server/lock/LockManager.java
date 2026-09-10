package com.humanfactor.emf.repository.server.lock;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.LockUnavailableException;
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

    /**
     * How long a granted lease runs before another owner may break it open.
     *
     * <h2>What this number is protecting, and what it costs</h2>
     * It is <b>not</b> sized to how long a sync takes. Measured across 100 clients on one project, a lock is held
     * for a p50 of 0.22&nbsp;ms and a p95 of 1&nbsp;ms, with the worst single hold observed at 43&nbsp;ms on a
     * larger model — so 30&nbsp;s is roughly 30,000&times; the typical hold. The lease exists for the case where
     * the holder <em>never</em> releases: its process died mid-sync. Until it expires, that project is locked.
     *
     * <p>So the number trades two failures against each other, and neither is the common path:
     *
     * <ul>
     *   <li><b>Too long</b> and a dead client blocks the project for that long. This is what 30&nbsp;s costs.</li>
     *   <li><b>Too short</b> and a <em>live</em> holder's lease expires mid-sync, a contender breaks it open, and
     *       the mutual exclusion that {@code sync} exists to provide is gone. The repository is not corrupted —
     *       the commit coordinator and the stale-base check still hold, and the original holder's commit is then
     *       refused rather than lost — but the atomic update-then-commit the caller asked for did not happen.</li>
     * </ul>
     *
     * <p>The default stays 30&nbsp;s because the safe direction is the expensive one, and the bound that matters
     * is the <em>slowest legitimate</em> hold on the slowest substrate, which is not the median and is not
     * something this repository has production data for. It is now configurable
     * ({@link #withLeaseMillis}) rather than hard-coded, which is the actual defect: an operator running a fast
     * in-process store who wants dead-client recovery in two seconds could not previously ask for it at all.
     */
    public static final long DEFAULT_LEASE_MILLIS = 30_000;

    private final LockStore store;
    private long leaseMillis = DEFAULT_LEASE_MILLIS;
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

    /**
     * Sets how long granted leases run. See {@link #DEFAULT_LEASE_MILLIS} for what the number trades — shortening
     * it speeds recovery from a dead holder and risks breaking a live one open.
     */
    public LockManager withLeaseMillis(long newLeaseMillis) {
        if (newLeaseMillis < 1) {
            throw new IllegalArgumentException("lease must be positive: " + newLeaseMillis);
        }
        this.leaseMillis = newLeaseMillis;
        return this;
    }

    /** The lease this manager grants, in milliseconds. */
    public long leaseMillis() {
        return leaseMillis;
    }

    public LockToken acquire(String projectId, String owner) {
        return acquire(projectId, owner, leaseMillis, System.currentTimeMillis());
    }

    public LockToken acquire(String projectId, String owner, long leaseMillis, long now) {
        // Read the prior lease before acquiring so a broken-open expired lease can be counted (§14.8).
        LockToken prior = metrics != null ? store.current(projectId) : null;
        LockToken token = store.tryAcquire(projectId, owner, leaseMillis, now);
        if (token == null) {
            if (metrics != null) metrics.recordLockRejected(); // live lease held by another (lock contention)
            // The holder's token is read either way; carry what it says rather than formatting one field of it
            // into a message and dropping the rest. The remaining lease is what lets a waiting client bound its
            // backoff and say something useful when it gives up — see LockUnavailableException on why it is a
            // ceiling and not a delay.
            LockToken holder = store.current(projectId);
            if (holder == null) {
                throw new LockUnavailableException(projectId, "unknown");
            }
            throw new LockUnavailableException(projectId, holder.owner(), Math.max(0, holder.expiresAt() - now));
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

    /**
     * Extends a lease this caller still holds, so a long critical section does not lose the project mid-flight.
     *
     * <p>The lease exists for the holder that <em>dies</em>, and a slow holder is indistinguishable from a dead
     * one from outside — which is why the fix is for the live holder to keep saying so, rather than for the lease
     * to be made long enough to cover the worst imaginable sync. A renewal either continues the same tenure or
     * fails; it never silently starts a new one over a project that changed hands in between.
     *
     * @throws LockUnavailableException if the lease has already been lost, carrying the current holder
     */
    public LockToken renew(String projectId, LockToken held, long now) {
        LockToken renewed = store.renew(projectId, held.id(), held.owner(), leaseMillis, now);
        if (renewed != null) {
            return renewed;
        }
        LockToken holder = store.current(projectId);
        if (holder == null) {
            throw new LockUnavailableException(projectId, "nobody");
        }
        throw new LockUnavailableException(projectId, holder.owner(), Math.max(0, holder.expiresAt() - now));
    }

    /** {@link #renew(String, LockToken, long)} against the system clock. */
    public LockToken renew(String projectId, LockToken held) {
        return renew(projectId, held, System.currentTimeMillis());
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
