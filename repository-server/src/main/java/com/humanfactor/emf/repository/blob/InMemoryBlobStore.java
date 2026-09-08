package com.humanfactor.emf.repository.blob;

import com.humanfactor.emf.repository.api.BlobRef;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory, SHA-256 content-addressed {@link BlobStore} with dedup and GC (spec §14.6). */
public final class InMemoryBlobStore implements BlobStore {

    private final Map<String, byte[]> blobs = new ConcurrentHashMap<>();

    /**
     * When each blob last arrived, so {@link #gc} can protect one whose commit has not been made yet.
     *
     * <p>Written on every {@code put}, including a deduplicating one: a second upload of identical content is a
     * client about to reference it, so the age that matters is the most recent arrival rather than the first.
     */
    private final Map<String, Instant> arrived = new ConcurrentHashMap<>();

    @Override
    public BlobRef put(byte[] data) {
        String hash = sha256(data);
        blobs.putIfAbsent(hash, data.clone()); // dedup: identical content stored once
        arrived.put(hash, Instant.now());      // ...but the clock restarts, see the field
        return new BlobRef(hash);
    }

    @Override
    public byte[] get(BlobRef ref) {
        byte[] data = blobs.get(ref.hash());
        return data == null ? null : data.clone();
    }

    @Override
    public boolean contains(BlobRef ref) {
        return blobs.containsKey(ref.hash());
    }

    @Override
    public int gc(Set<BlobRef> reachable, Duration minimumAge) {
        Set<String> keep = new java.util.HashSet<>();
        for (BlobRef ref : reachable) {
            keep.add(ref.hash());
        }
        Instant cutoff = Instant.now().minus(minimumAge);
        int collected = 0;
        for (Iterator<String> it = blobs.keySet().iterator(); it.hasNext(); ) {
            String hash = it.next();
            if (keep.contains(hash)) {
                continue;
            }
            Instant when = arrived.get(hash);
            // No recorded arrival means the blob predates this bookkeeping, which makes it old, not new.
            if (when != null && when.isAfter(cutoff)) {
                continue; // uploaded within the grace window; its commit may still be coming
            }
            it.remove();
            arrived.remove(hash);
            collected++;
        }
        return collected;
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
