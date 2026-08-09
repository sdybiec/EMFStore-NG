package com.humanfactor.emf.repository.blob;

import com.humanfactor.emf.repository.api.BlobRef;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory, SHA-256 content-addressed {@link BlobStore} with dedup and GC (spec §14.6). */
public final class InMemoryBlobStore implements BlobStore {

    private final Map<String, byte[]> blobs = new ConcurrentHashMap<>();

    @Override
    public BlobRef put(byte[] data) {
        String hash = sha256(data);
        blobs.putIfAbsent(hash, data.clone()); // dedup: identical content stored once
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
    public int gc(Set<BlobRef> reachable) {
        Set<String> keep = new java.util.HashSet<>();
        for (BlobRef ref : reachable) {
            keep.add(ref.hash());
        }
        int collected = 0;
        for (Iterator<String> it = blobs.keySet().iterator(); it.hasNext(); ) {
            if (!keep.contains(it.next())) {
                it.remove();
                collected++;
            }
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
