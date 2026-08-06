package com.humanfactor.emf.repository.server.snapshot;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-node {@link ConfigurableSnapshotPolicy}: a global default with in-memory per-project overrides. Fast
 * (a map lookup per commit) and single-JVM. For a fleet where overrides must be honored on whichever node
 * commits, use {@link JdbcSnapshotPolicy}.
 */
public final class InMemorySnapshotPolicy implements ConfigurableSnapshotPolicy {

    private final int defaultInterval;
    private final Map<String, Integer> overrides = new ConcurrentHashMap<>();

    public InMemorySnapshotPolicy(int defaultInterval) {
        this.defaultInterval = Math.max(1, defaultInterval);
    }

    @Override
    public int intervalFor(String projectId) {
        return overrides.getOrDefault(projectId, defaultInterval);
    }

    @Override
    public int defaultInterval() {
        return defaultInterval;
    }

    @Override
    public Integer overrideFor(String projectId) {
        return overrides.get(projectId);
    }

    @Override
    public void setInterval(String projectId, int interval) {
        if (interval < 1) {
            throw new IllegalArgumentException("snapshot interval must be >= 1: " + interval);
        }
        overrides.put(projectId, interval);
    }

    @Override
    public void clear(String projectId) {
        overrides.remove(projectId);
    }
}
