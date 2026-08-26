package com.humanfactor.emf.repository.clientkit.files;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** {@link LocalBlobCache} — cloning immutability, byte accounting, and the LRU byte-budget eviction (ADR 0016 phase 5). */
class LocalBlobCacheTest {

    private static byte[] bytesOf(int len, int fill) {
        byte[] b = new byte[len];
        java.util.Arrays.fill(b, (byte) fill);
        return b;
    }

    @Test
    void storesDefensiveCopiesSoCachedBlobsAreImmutable() {
        LocalBlobCache cache = new LocalBlobCache();
        byte[] original = {1, 2, 3};
        cache.put("h", original);
        original[0] = 99; // mutate the caller's buffer after put

        byte[] got = cache.get("h");
        assertArrayEquals(new byte[] {1, 2, 3}, got);
        got[1] = 42; // mutate the returned buffer
        assertArrayEquals(new byte[] {1, 2, 3}, cache.get("h")); // the store is unchanged
        assertTrue(cache.contains("h"));
        assertEquals(1, cache.size());
    }

    @Test
    void tracksTotalBytesAndClearZerosIt() {
        LocalBlobCache cache = new LocalBlobCache();
        cache.put("a", bytesOf(10, 1));
        cache.put("b", bytesOf(5, 2));
        assertEquals(15, cache.bytes());
        cache.put("a", bytesOf(20, 3)); // replacing "a" adjusts the footprint (10 → 20)
        assertEquals(25, cache.bytes());

        cache.clear();
        assertEquals(0, cache.bytes());
        assertEquals(0, cache.size());
        assertNull(cache.get("a"));
    }

    @Test
    void evictsLeastRecentlyUsedEntriesToStayWithinBudget() {
        LocalBlobCache cache = new LocalBlobCache(25); // budget: 25 bytes
        cache.put("a", bytesOf(10, 1));
        cache.put("b", bytesOf(10, 2));
        cache.get("a"); // touch "a" — now "b" is the least-recently-used
        cache.put("c", bytesOf(10, 3)); // 30 > 25 → evict the LRU ("b")

        assertTrue(cache.bytes() <= cache.maxBytes());
        assertTrue(cache.contains("a"));
        assertFalse(cache.contains("b")); // the LRU entry went
        assertTrue(cache.contains("c"));
        assertEquals(20, cache.bytes());
    }

    @Test
    void keepsASingleBlobLargerThanTheWholeBudget() {
        LocalBlobCache cache = new LocalBlobCache(8);
        cache.put("big", bytesOf(100, 7)); // larger than the budget, but it is the only entry
        assertTrue(cache.contains("big"));
        assertEquals(1, cache.size());
        assertEquals(100, cache.bytes());
    }

    @Test
    void evictDropsOneEntryAndAdjustsBytes() {
        LocalBlobCache cache = new LocalBlobCache();
        cache.put("a", bytesOf(10, 1));
        cache.put("b", bytesOf(5, 2));
        cache.evict("a");
        assertFalse(cache.contains("a"));
        assertEquals(5, cache.bytes());
        cache.evict("missing"); // no-op
        assertEquals(5, cache.bytes());
    }

    @Test
    void rejectsANonPositiveBudget() {
        assertThrows(IllegalArgumentException.class, () -> new LocalBlobCache(0));
        assertThrows(IllegalArgumentException.class, () -> new LocalBlobCache(-1));
    }
}
