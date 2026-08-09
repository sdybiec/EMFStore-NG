package com.humanfactor.emf.repository.observability;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The reuse-distance profiler: cold vs finite (no-reuse vs undersized), bucket placement, shadow bound, export. */
class ReuseDistanceProfilerTest {

    // budget 1000 B, shadow 8 KB, no sampling → buckets at 250,500,1000,2000,4000,8000.
    private ReuseDistanceProfiler profiler() {
        return new ReuseDistanceProfiler(1_000, 8_000, 1);
    }

    @Test
    void aNoReuseStreamIsAllCold() {
        ReuseDistanceProfiler p = profiler();
        for (int i = 0; i < 20; i++) {
            p.access("k" + i, 100); // every key distinct → never reused
        }
        assertEquals(20, p.coldAccesses(), "distinct-only stream has no reuse");
        assertEquals(0, p.distances().count(), "no finite reuse distances recorded");
    }

    @Test
    void tightReuseLandsInTheSmallBuckets() {
        ReuseDistanceProfiler p = profiler();
        p.access("a", 100);
        p.access("a", 100); // immediate re-access → tiny distance (≤ budget), a hit at the current size

        assertEquals(1, p.coldAccesses(), "only the first sight is cold");
        assertEquals(1, p.distances().count());
        assertTrue(p.distances().sum() <= 1_000, "reuse distance is within the budget → cacheable now");
    }

    @Test
    void reuseBeyondTheBudgetIsCountedAboveIt() {
        ReuseDistanceProfiler p = profiler();
        p.access("a", 100);
        for (int i = 0; i < 30; i++) {
            p.access("d" + i, 100); // ~3000 B of distinct traffic between the two 'a' accesses
        }
        p.access("a", 100);

        assertEquals(1, p.distances().count(), "the 'a' reuse is the one finite distance");
        assertTrue(p.distances().sum() > 1_000, "distance exceeds the budget → a bigger cache would capture it");
        // cumulative count at the 1000-byte bucket (index 2) is 0 → nothing ≤ budget from the reuse
        assertEquals(0, p.distances().cumulativeCount(2), "the reuse is above the budget bucket");
    }

    @Test
    void reuseBeyondTheShadowWindowReadsAsCold() {
        ReuseDistanceProfiler p = profiler(); // shadow 8 KB
        p.access("a", 100);
        for (int i = 0; i < 100; i++) {
            p.access("d" + i, 100); // 10 KB of traffic > 8 KB shadow → 'a' is evicted from tracking
        }
        p.access("a", 100); // its prior touch is gone → looks cold, not a huge finite distance

        assertTrue(p.coldAccesses() >= 2, "'a' re-access beyond the shadow is compulsory-like");
    }

    @Test
    void spatialSamplingKeepsAFractionOfKeys() {
        ReuseDistanceProfiler sampled = new ReuseDistanceProfiler(1_000, 8_000, 4); // keep ~1/4 of keys
        for (int i = 0; i < 400; i++) {
            sampled.access("k" + i, 100);
        }
        int tracked = sampled.trackedKeys();
        assertTrue(tracked > 0 && tracked < 400, "sampling tracks a strict subset: " + tracked);
    }

    @Test
    void exportsReuseDistanceFamilies() {
        ReuseDistanceProfiler p = profiler();
        p.access("a", 100);
        p.access("b", 100);
        p.access("a", 100);
        PrometheusExporter exporter = new PrometheusExporter();
        p.export(exporter);
        String text = exporter.expose();

        assertTrue(text.contains("# TYPE vellum_snapshot_cache_reuse_distance_bytes histogram"), text);
        assertTrue(text.contains("vellum_snapshot_cache_reuse_distance_bytes_bucket"), text);
        assertTrue(text.contains("vellum_snapshot_cache_cold_accesses_total 2"), text); // a,b first-seen
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new ReuseDistanceProfiler(0, 8_000, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReuseDistanceProfiler(1_000, 500, 1)); // shadow < budget
        assertThrows(IllegalArgumentException.class, () -> new ReuseDistanceProfiler(1_000, 8_000, 0)); // sampleRate < 1
    }
}
