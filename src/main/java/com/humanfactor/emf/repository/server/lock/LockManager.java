package com.humanfactor.emf.repository.server.lock;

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

    public LockManager() {
        this(new InMemoryLockStore());
    }

    /** Uses a shared {@link LockStore} (e.g. {@link JdbcLockStore}) for fleet-wide locking. */
    public LockManager(LockStore store) {
        this.store = store;
    }

    public LockToken acquire(String projectId, String owner) {
        return acquire(projectId, owner, DEFAULT_LEASE_MILLIS, System.currentTimeMillis());
    }

    public LockToken acquire(String projectId, String owner, long leaseMillis, long now) {
        LockToken token = store.tryAcquire(projectId, owner, leaseMillis, now);
        if (token == null) {
            LockToken holder = store.current(projectId);
            throw new LockUnavailableException(projectId, holder == null ? "unknown" : holder.owner());
        }
        return token;
    }

    public void release(String projectId, LockToken token) {
        store.release(projectId, token.id());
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
