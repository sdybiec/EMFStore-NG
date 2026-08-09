package com.humanfactor.emf.repository.observability;

/**
 * A read-only view of a snapshot cache's statistics, so {@link PerformanceMetrics} can export cache health
 * (spec §12, §13.3.1) without the low-level observability package depending on the cache SPI. The snapshot
 * cache's stats record implements this; a deployment wires it in with
 * {@code metrics.trackSnapshotCache(() -> cache.stats())}.
 */
public interface CacheStatsSource {

    long hits();

    long misses();

    long evictions();

    long residentBytes();

    int entries();

    /** Fraction of lookups served from cache — the signal that sizes the byte budget against the working set. */
    default double hitRatio() {
        long total = hits() + misses();
        return total == 0 ? 0.0 : (double) hits() / total;
    }
}
