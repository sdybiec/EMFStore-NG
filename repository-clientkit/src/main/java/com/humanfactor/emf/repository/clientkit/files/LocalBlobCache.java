package com.humanfactor.emf.repository.clientkit.files;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A small, <b>bounded</b> in-memory {@code hash → bytes} cache (drill-down {@code vellum-rcp-file-attachments.md} §4).
 * It makes two things work: an <em>offline attach</em> (the bytes are available for Open the instant they are hashed,
 * before any upload) and a fast re-Open (no re-fetch). Bytes are cloned on the way in and out so a cached blob is
 * immutable — mirrors the content-addressed {@code BlobStore}. Content-addressing means an entry never goes stale: a
 * given hash always maps to the same bytes, so evicting one is always safe (it is re-hashed or re-fetched on demand).
 *
 * <p>The cache holds itself under a byte budget (ADR&nbsp;0016 phase&nbsp;5): once the total cached bytes exceed
 * {@link #maxBytes()} a {@code put} evicts the <b>least-recently-used</b> entries until back within budget, so a
 * long-lived session cannot grow it without bound. A single blob larger than the whole budget is kept rather than
 * evicted the instant it is added. {@link #bytes()} exposes the current footprint for storage accounting, and
 * {@link #clear()} / {@link #evict(String)} drop entries explicitly. Thread-safe: every operation is synchronized.
 */
public final class LocalBlobCache {

    /** Default byte budget — 64&nbsp;MiB of attachment bytes held in memory before LRU eviction kicks in. */
    public static final long DEFAULT_MAX_BYTES = 64L * 1024 * 1024;

    private final long maxBytes;
    // access-ordered, so the eldest entry in iteration order is the least-recently-used (get/put both count as access).
    private final LinkedHashMap<String, byte[]> byHash = new LinkedHashMap<>(16, 0.75f, true);
    private long totalBytes;

    /** A cache bounded at {@link #DEFAULT_MAX_BYTES}. */
    public LocalBlobCache() {
        this(DEFAULT_MAX_BYTES);
    }

    /** A cache bounded at {@code maxBytes} total attachment bytes (must be positive). */
    public LocalBlobCache(long maxBytes) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive: " + maxBytes);
        }
        this.maxBytes = maxBytes;
    }

    /** Caches {@code bytes} under {@code hash} (a defensive copy), evicting LRU entries to stay within budget. */
    public synchronized void put(String hash, byte[] bytes) {
        byte[] copy = bytes.clone();
        byte[] prior = byHash.put(hash, copy);
        if (prior != null) {
            totalBytes -= prior.length;
        }
        totalBytes += copy.length;
        evictToBudget();
    }

    /** The cached bytes for {@code hash} (a fresh copy), or {@code null} if absent. Marks the entry most-recently-used. */
    public synchronized byte[] get(String hash) {
        byte[] bytes = byHash.get(hash);
        return bytes == null ? null : bytes.clone();
    }

    public synchronized boolean contains(String hash) {
        return byHash.containsKey(hash);
    }

    public synchronized int size() {
        return byHash.size();
    }

    /** The total cached attachment bytes currently held — the cache's live footprint, for storage accounting. */
    public synchronized long bytes() {
        return totalBytes;
    }

    /** The byte budget the cache holds itself under (LRU eviction keeps {@link #bytes()} at or below this). */
    public long maxBytes() {
        return maxBytes;
    }

    /** Drops one entry if present, adjusting the footprint. A missing hash is a no-op. */
    public synchronized void evict(String hash) {
        byte[] prior = byHash.remove(hash);
        if (prior != null) {
            totalBytes -= prior.length;
        }
    }

    /** Empties the cache. */
    public synchronized void clear() {
        byHash.clear();
        totalBytes = 0;
    }

    private void evictToBudget() {
        // Evict least-recently-used entries until within budget; never evict the sole entry, so a single blob larger
        // than the whole budget is honored for the put that just added it rather than dropped immediately.
        Iterator<Map.Entry<String, byte[]>> it = byHash.entrySet().iterator();
        while (totalBytes > maxBytes && byHash.size() > 1 && it.hasNext()) {
            Map.Entry<String, byte[]> eldest = it.next();
            totalBytes -= eldest.getValue().length;
            it.remove();
        }
    }
}
