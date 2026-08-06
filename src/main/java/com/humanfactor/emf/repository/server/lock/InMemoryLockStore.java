package com.humanfactor.emf.repository.server.lock;

import com.humanfactor.emf.repository.server.lock.LockManager.LockToken;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single-node, in-memory {@link LockStore} (spec §7.3) — the default. A fleet shares a
 * {@link JdbcLockStore} instead. Acquisition is serialized by a monitor so the check-then-set
 * is atomic within the node.
 */
public final class InMemoryLockStore implements LockStore {

    private final Map<String, LockToken> locks = new ConcurrentHashMap<>();
    private final AtomicLong counter = new AtomicLong();

    @Override
    public synchronized LockToken tryAcquire(String projectId, String owner, long leaseMillis, long now) {
        LockToken current = locks.get(projectId);
        if (current != null && current.expiresAt() > now && !current.owner().equals(owner)) {
            return null; // a live lease held by someone else
        }
        LockToken token = new LockToken(projectId, owner, now + leaseMillis, counter.incrementAndGet());
        locks.put(projectId, token);
        return token;
    }

    @Override
    public synchronized void release(String projectId, long tokenId) {
        LockToken current = locks.get(projectId);
        if (current != null && current.id() == tokenId) {
            locks.remove(projectId);
        }
    }

    @Override
    public synchronized LockToken current(String projectId) {
        return locks.get(projectId);
    }
}
