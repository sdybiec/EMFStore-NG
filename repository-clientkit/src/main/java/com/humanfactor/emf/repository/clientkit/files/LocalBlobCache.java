package com.humanfactor.emf.repository.clientkit.files;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A small in-memory {@code hash → bytes} cache (drill-down {@code vellum-rcp-file-attachments.md} §4). It makes
 * two things work: an <em>offline attach</em> (the bytes are available for Open the instant they are hashed, before
 * any upload) and a fast re-Open (no re-fetch). Bytes are cloned on the way in and out so a cached blob is
 * immutable — mirrors the content-addressed {@code BlobStore}. Content-addressing means an entry never goes stale:
 * a given hash always maps to the same bytes.
 */
public final class LocalBlobCache {

    private final Map<String, byte[]> byHash = new ConcurrentHashMap<>();

    /** Caches {@code bytes} under {@code hash} (a defensive copy). */
    public void put(String hash, byte[] bytes) {
        byHash.put(hash, bytes.clone());
    }

    /** The cached bytes for {@code hash} (a fresh copy), or {@code null} if absent. */
    public byte[] get(String hash) {
        byte[] bytes = byHash.get(hash);
        return bytes == null ? null : bytes.clone();
    }

    public boolean contains(String hash) {
        return byHash.containsKey(hash);
    }

    public int size() {
        return byHash.size();
    }
}
