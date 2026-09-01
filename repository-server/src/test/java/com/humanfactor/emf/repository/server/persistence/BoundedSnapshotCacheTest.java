package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The JDK-only size-weighted LRU: hit/miss, byte-budget eviction, access-order recency, invalidation. */
class BoundedSnapshotCacheTest {

    private static final String P = "proj";
    private final LogMessage log = new LogMessage("t", Instant.EPOCH, "m");

    private Version ver(String id) {
        return new Version(VersionId.of(id), Branch.DEFAULT, 0, null, null, new ChangePackage(List.of(), log), null);
    }

    private VersionId id(String v) {
        return VersionId.of(v);
    }

    @Test
    void hitAndMissAreServedAndCounted() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(1_000);
        Version a = ver("a");
        cache.put(P, id("a"), a, 100);

        assertSame(a, cache.get(P, id("a")), "a present → hit returns the cached instance");
        assertNull(cache.get(P, id("b")), "b absent → miss");

        SnapshotCache.Stats s = cache.stats();
        assertEquals(1, s.hits());
        assertEquals(1, s.misses());
        assertEquals(1, s.entries());
        assertEquals(100, s.residentBytes());
        assertEquals(0.5, s.hitRatio());
    }

    @Test
    void evictsLeastRecentlyUsedWhenOverBudget() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(250);
        cache.put(P, id("a"), ver("a"), 100);
        cache.put(P, id("b"), ver("b"), 100);
        cache.put(P, id("c"), ver("c"), 100); // 300 > 250 → evict the eldest (a)

        assertNull(cache.get(P, id("a")), "a was least-recently-used → evicted");
        assertNotNull(cache.get(P, id("b")));
        assertNotNull(cache.get(P, id("c")));
        assertEquals(1, cache.stats().evictions());
        assertEquals(200, cache.stats().residentBytes());
    }

    @Test
    void accessOrderKeepsTheRecentlyUsedEntry() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(250);
        cache.put(P, id("a"), ver("a"), 100);
        cache.put(P, id("b"), ver("b"), 100);
        cache.get(P, id("a"));                 // touch a → now most-recently-used
        cache.put(P, id("c"), ver("c"), 100);  // over budget → evict the eldest, now b

        assertNotNull(cache.get(P, id("a")), "a was accessed, so it survives");
        assertNull(cache.get(P, id("b")), "b was the least-recently-used → evicted");
        assertNotNull(cache.get(P, id("c")));
    }

    @Test
    void invalidateRemovesAndFreesBytes() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(1_000);
        cache.put(P, id("a"), ver("a"), 100);
        cache.invalidate(P, id("a"));

        assertNull(cache.get(P, id("a")));
        assertEquals(0, cache.stats().residentBytes());
        assertEquals(0, cache.stats().entries());
    }

    @Test
    void doesNotAdmitAnEntryLargerThanTheBudget() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(100);
        cache.put(P, id("x"), ver("x"), 200); // bigger than the whole cache

        assertNull(cache.get(P, id("x")), "an oversized entry is not admitted");
        assertEquals(0, cache.stats().entries());
        assertEquals(0, cache.stats().residentBytes());
    }

    @Test
    void reinsertingSameKeyReplacesItsWeight() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(1_000);
        cache.put(P, id("a"), ver("a"), 100);
        cache.put(P, id("a"), ver("a"), 40); // same key, new weight

        assertEquals(1, cache.stats().entries());
        assertEquals(40, cache.stats().residentBytes(), "resident weight reflects the replacement, not the sum");
    }

    @Test
    void keyIncludesProjectSoIdsDoNotCollideAcrossProjects() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(1_000);
        Version inA = ver("v0");
        Version inB = ver("v0");
        cache.put("a", id("v0"), inA, 100);
        cache.put("b", id("v0"), inB, 100);

        assertSame(inA, cache.get("a", id("v0")));
        assertSame(inB, cache.get("b", id("v0")));
    }

    @Test
    void budgetMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new BoundedSnapshotCache(0));
    }

    @Test
    void resizingSmallerEvictsLeastRecentlyUsedToFit() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(1_000);
        for (int i = 0; i < 8; i++) {
            cache.put(P, id("k" + i), ver("k" + i), 100); // 800 resident, fits 1000
        }
        assertEquals(8, cache.stats().entries());

        cache.resize(250); // hot-shrink

        assertEquals(250, cache.budgetBytes());
        assertTrue(cache.stats().residentBytes() <= 250, "resident weight now fits the smaller budget");
        assertEquals(2, cache.stats().entries(), "only the two most-recently-used survive");
        assertNotNull(cache.get(P, id("k7")), "the most-recently-used survives the shrink");
        assertNull(cache.get(P, id("k0")), "an old entry is evicted by the shrink");
    }

    @Test
    void resizingLargerAdmitsMoreWithoutEvicting() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(250);
        cache.put(P, id("a"), ver("a"), 100);
        cache.put(P, id("b"), ver("b"), 100);

        cache.resize(1_000); // hot-grow
        cache.put(P, id("c"), ver("c"), 100);
        cache.put(P, id("d"), ver("d"), 100);

        assertEquals(1_000, cache.budgetBytes());
        assertEquals(4, cache.stats().entries(), "the larger budget holds all four, no eviction");
        assertEquals(0, cache.stats().evictions());
    }

    @Test
    void growingLetsAPreviouslyOversizedEntryIn() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(250);
        cache.put(P, id("big"), ver("big"), 400); // rejected — bigger than the budget
        assertNull(cache.get(P, id("big")));

        cache.resize(1_000);
        cache.put(P, id("big"), ver("big"), 400); // now it fits
        assertNotNull(cache.get(P, id("big")));
    }

    @Test
    void resizeRejectsNonPositive() {
        assertThrows(IllegalArgumentException.class, () -> new BoundedSnapshotCache(1_000).resize(0));
    }

    @Test
    void theSpiRejectsResizeByDefault() {
        SnapshotCache noResize = new SnapshotCache() {
            public com.humanfactor.emf.repository.version.Version get(String p, com.humanfactor.emf.repository.version.VersionId i) { return null; }
            public void put(String p, com.humanfactor.emf.repository.version.VersionId i, com.humanfactor.emf.repository.version.Version v, long w) { }
            public void invalidate(String p, com.humanfactor.emf.repository.version.VersionId i) { }
            public void invalidateProject(String p) { }
            public Stats stats() { return new Stats(0, 0, 0, 0, 0); }
        };
        assertThrows(UnsupportedOperationException.class, () -> noResize.resize(1_000));
    }
}
