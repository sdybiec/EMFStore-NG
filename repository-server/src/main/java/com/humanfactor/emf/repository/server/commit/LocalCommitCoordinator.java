package com.humanfactor.emf.repository.server.commit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Single-node {@link CommitCoordinator} (spec §7.1) — the default. A per-project monitor makes
 * the commit critical section atomic within one JVM; a fleet uses {@link JdbcCommitCoordinator}.
 */
public final class LocalCommitCoordinator implements CommitCoordinator {

    private final Map<String, Object> monitors = new ConcurrentHashMap<>();

    @Override
    public <T> T inCriticalSection(String projectId, Supplier<T> action) {
        synchronized (monitors.computeIfAbsent(projectId, k -> new Object())) {
            return action.get();
        }
    }
}
