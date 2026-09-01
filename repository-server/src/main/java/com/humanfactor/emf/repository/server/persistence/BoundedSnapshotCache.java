package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The JDK-only default {@link SnapshotCache}: a <b>size-weighted LRU</b> with a byte budget. Entries are
 * evicted least-recently-used-first once the resident bytes exceed the budget, so memory is bounded by a
 * heap-fraction ceiling rather than an entry count — the right knob when snapshot sizes vary by ~45×.
 *
 * <p>Backed by an access-ordered {@link LinkedHashMap} under a monitor. Simple and correct for the shared
 * server cache; a deployment wanting lock-striped concurrency or frequency-aware eviction can bind Caffeine
 * behind the {@link SnapshotCache} SPI instead. A single version larger than the whole budget is not cached
 * (it would immediately evict itself), so one oversized snapshot never thrashes the cache.
 */
public final class BoundedSnapshotCache implements SnapshotCache {

    private record Key(String projectId, VersionId id) {
    }

    private record Entry(Version version, long weight) {
    }

    private long budgetBytes; // mutable via resize(), guarded by the monitor
    private final LinkedHashMap<Key, Entry> map = new LinkedHashMap<>(64, 0.75f, true); // access-ordered = LRU
    private long residentBytes;
    private long hits;
    private long misses;
    private long evictions;

    /** @param budgetBytes the maximum resident weight; entries beyond it are evicted LRU-first. */
    public BoundedSnapshotCache(long budgetBytes) {
        if (budgetBytes <= 0) {
            throw new IllegalArgumentException("budgetBytes must be positive: " + budgetBytes);
        }
        this.budgetBytes = budgetBytes;
    }

    @Override
    public synchronized Version get(String projectId, VersionId id) {
        Entry entry = map.get(new Key(projectId, id)); // access marks it most-recently-used
        if (entry == null) {
            misses++;
            return null;
        }
        hits++;
        return entry.version();
    }

    @Override
    public synchronized void put(String projectId, VersionId id, Version version, long weightBytes) {
        if (weightBytes <= 0 || weightBytes > budgetBytes) {
            return; // un-weighable, or bigger than the whole cache — do not admit it
        }
        Key key = new Key(projectId, id);
        Entry previous = map.put(key, new Entry(version, weightBytes));
        residentBytes += weightBytes - (previous == null ? 0 : previous.weight());
        evictToBudget();
    }

    @Override
    public synchronized void invalidate(String projectId, VersionId id) {
        Entry removed = map.remove(new Key(projectId, id));
        if (removed != null) {
            residentBytes -= removed.weight();
        }
    }

    @Override
    public synchronized void invalidateProject(String projectId) {
        var it = map.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            if (e.getKey().projectId().equals(projectId)) {
                residentBytes -= e.getValue().weight();
                it.remove();
            }
        }
    }

    @Override
    public synchronized void resize(long newBudgetBytes) {
        if (newBudgetBytes <= 0) {
            throw new IllegalArgumentException("budgetBytes must be positive: " + newBudgetBytes);
        }
        budgetBytes = newBudgetBytes;
        evictToBudget(); // shrink: drop LRU entries to fit the smaller budget; grow: nothing to evict
    }

    /** The current byte budget (for admin display / retune math). */
    public synchronized long budgetBytes() {
        return budgetBytes;
    }

    @Override
    public synchronized Stats stats() {
        return new Stats(hits, misses, evictions, residentBytes, map.size());
    }

    /** Evicts least-recently-used entries until the resident weight fits the budget. */
    private void evictToBudget() {
        Iterator<Map.Entry<Key, Entry>> lru = map.entrySet().iterator();
        while (residentBytes > budgetBytes && lru.hasNext()) {
            Map.Entry<Key, Entry> eldest = lru.next(); // access order → eldest is least-recently-used
            residentBytes -= eldest.getValue().weight();
            lru.remove();
            evictions++;
        }
    }
}
