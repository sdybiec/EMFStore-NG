package com.humanfactor.emf.repository.server;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-project leased locks for {@code sync} (spec §7.3, §14.8). A lock has a lease; a
 * lock past its lease is automatically reclaimable by another owner (the stale-lock
 * break of §13.3/§14.8), so a dead client never blocks the project forever.
 *
 * <p>Time is injected as {@code now} so lease behavior is deterministically testable.
 */
public final class LockManager {

    /** An opaque, ownable lock lease. */
    public record LockToken(String projectId, String owner, long expiresAt, long id) {
    }

    private static final long DEFAULT_LEASE_MILLIS = 30_000;

    private final Map<String, LockToken> locks = new ConcurrentHashMap<>();
    private long counter;

    public LockToken acquire(String projectId, String owner) {
        return acquire(projectId, owner, DEFAULT_LEASE_MILLIS, System.currentTimeMillis());
    }

    public synchronized LockToken acquire(String projectId, String owner, long leaseMillis, long now) {
        LockToken current = locks.get(projectId);
        if (current != null && current.expiresAt() > now && !current.owner().equals(owner)) {
            throw new LockUnavailableException(projectId, current.owner());
        }
        LockToken token = new LockToken(projectId, owner, now + leaseMillis, ++counter);
        locks.put(projectId, token);
        return token;
    }

    public synchronized void release(String projectId, LockToken token) {
        LockToken current = locks.get(projectId);
        if (current != null && current.id() == token.id()) {
            locks.remove(projectId);
        }
    }

    /** Whether the project is currently locked (lease not expired) at {@code now}. */
    public synchronized boolean isHeld(String projectId, long now) {
        LockToken current = locks.get(projectId);
        return current != null && current.expiresAt() > now;
    }

    /** Whether a live lock is held by someone other than {@code owner} at {@code now}. */
    public synchronized boolean heldByOther(String projectId, String owner, long now) {
        LockToken current = locks.get(projectId);
        return current != null && current.expiresAt() > now && !current.owner().equals(owner);
    }
}
