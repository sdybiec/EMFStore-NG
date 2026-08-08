package com.humanfactor.emf.repository.observability;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A reuse-distance profiler for the snapshot cache (spec §12, §13.3.1): it turns the "is a low hit ratio a
 * <em>thrash</em> (cache too small) or a <em>no-reuse</em> workload (cache can't help)?" question — which
 * otherwise needs two signals read together (hit ratio vs residency-at-budget) — into a single distribution.
 *
 * <p>For each access it records the <b>weighted reuse distance</b>: the bytes accessed since that key was last
 * touched. Buckets are set relative to the cache byte budget, so the shape reads directly:
 * <ul>
 *   <li><b>mass ≤ budget</b> — accesses a cache of the current size already captures (hits);</li>
 *   <li><b>mass in (budget, 8×budget]</b> — reuse the workload <em>has</em> but the current budget misses: a
 *       bigger cache converts these to hits → <b>undersized</b>;</li>
 *   <li><b>cold accesses</b> (never seen within the tracked window) — no reuse to capture at any size → the
 *       cache can't help; don't grow the budget.</li>
 * </ul>
 *
 * <p><b>Honesty about the measure.</b> The cold-vs-finite split (is there reuse at all?) is exact within the
 * shadow window. The distance <em>magnitude</em> is a byte clock — bytes accessed since the last touch — which
 * upper-bounds true LRU stack distance (temporal re-access inflates it), so it errs toward "needs a bigger
 * cache," never the reverse. A bounded byte-sized <b>shadow</b> caps memory (reuse beyond it counts as cold),
 * and optional <b>spatial sampling</b> (a key is wholly in or out by its hash) keeps the hot-path lock and
 * memory cost down while preserving the distribution — distances are scaled by the sample rate.
 *
 * <p>Attach it to a {@code CachingPersistenceProvider} and export it through {@link PerformanceMetrics}; it is a
 * diagnostic (synchronized), best enabled temporarily or sampled under high load.
 */
public final class ReuseDistanceProfiler {

    private static final class Seen {
        long clock;
        long weight;
    }

    // Buckets as multiples of the budget, so a reader sees "≤ budget" (hit) vs "> budget" (bigger cache helps).
    private static final double[] BUDGET_MULTIPLES = {0.25, 0.5, 1, 2, 4, 8};

    private final Histogram distances;
    private final long shadowBytes;
    private final int sampleRate;
    private final LinkedHashMap<String, Seen> lastSeen = new LinkedHashMap<>(256, 0.75f, true); // access-ordered
    private long shadowResident;
    private long clock; // cumulative weight of accesses recorded so far
    private long coldAccesses;

    /**
     * @param budgetBytes the cache byte budget the buckets are scaled to
     * @param shadowBytes how far back reuse is tracked (≥ budget; e.g. 8× budget) — reuse beyond it reads as cold
     * @param sampleRate  keep 1-in-N keys (spatial, by hash); 1 profiles every access
     */
    public ReuseDistanceProfiler(long budgetBytes, long shadowBytes, int sampleRate) {
        if (budgetBytes <= 0 || shadowBytes < budgetBytes || sampleRate < 1) {
            throw new IllegalArgumentException("require budget>0, shadow>=budget, sampleRate>=1");
        }
        this.shadowBytes = shadowBytes;
        this.sampleRate = sampleRate;
        double[] buckets = new double[BUDGET_MULTIPLES.length];
        for (int i = 0; i < buckets.length; i++) {
            buckets[i] = BUDGET_MULTIPLES[i] * budgetBytes;
        }
        this.distances = new Histogram(buckets);
    }

    /** Records one cache access of {@code key} weighing {@code weightBytes} ({@code <0} ⇒ use the remembered weight). */
    public synchronized void access(String key, long weightBytes) {
        if (sampleRate > 1 && Math.floorMod(key.hashCode(), sampleRate) != 0) {
            return; // not in the spatial sample — skip wholesale so reuse chains stay intact for sampled keys
        }
        Seen seen = lastSeen.get(key); // access-order marks it most-recently-used
        long weight = weightBytes >= 0 ? weightBytes : (seen == null ? 0 : seen.weight);
        if (seen == null) {
            coldAccesses++;
            seen = new Seen();
            lastSeen.put(key, seen);
        } else {
            distances.observe((double) (clock - seen.clock) * sampleRate); // scale sampled bytes → estimated true
            shadowResident -= seen.weight;
        }
        seen.clock = clock;
        seen.weight = weight;
        shadowResident += weight;
        clock += weight;
        evictShadow();
    }

    /** Drops the least-recently-used tracked keys once the shadow exceeds its byte bound. */
    private void evictShadow() {
        Iterator<Map.Entry<String, Seen>> lru = lastSeen.entrySet().iterator();
        while (shadowResident > shadowBytes && lastSeen.size() > 1 && lru.hasNext()) {
            shadowResident -= lru.next().getValue().weight;
            lru.remove();
        }
    }

    public Histogram distances() {
        return distances;
    }

    public synchronized long coldAccesses() {
        return coldAccesses;
    }

    public synchronized int trackedKeys() {
        return lastSeen.size();
    }

    /** Renders the reuse-distance families onto the shared exporter (spec §13.3.1). */
    public void export(PrometheusExporter exporter) {
        exporter.histogram("vellum_snapshot_cache_reuse_distance_bytes",
                "Weighted reuse distance — bytes accessed since a version was last read (cache-sizing signal)",
                distances);
        exporter.counter("vellum_snapshot_cache_cold_accesses_total",
                "Accesses with no prior reuse within the tracked window (no reuse / compulsory miss)",
                coldAccesses());
    }
}
