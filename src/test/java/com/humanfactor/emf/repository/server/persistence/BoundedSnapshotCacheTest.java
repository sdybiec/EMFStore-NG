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
}
