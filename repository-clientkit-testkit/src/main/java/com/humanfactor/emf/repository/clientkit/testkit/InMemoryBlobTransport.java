package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.BlobTransport;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A reusable in-memory {@link BlobTransport} for tests and offline development — a content-addressed store that
 * mirrors the server's behaviour: {@code putBlob} returns the lowercase-hex SHA-256 of the bytes and stores
 * identical content once; {@code getBlob} returns a copy, or {@code null} when the hash is absent. Verified against
 * {@link BlobTransportContract}, so it behaves like the real HTTP binding.
 */
public final class InMemoryBlobTransport implements BlobTransport {

    private final Map<String, byte[]> content = new ConcurrentHashMap<>();

    @Override
    public String putBlob(byte[] bytes) {
        String hash = BlobService.sha256(bytes);
        content.putIfAbsent(hash, bytes.clone()); // content-addressed: identical bytes stored once
        return hash;
    }

    @Override
    public byte[] getBlob(String hash) {
        byte[] bytes = content.get(hash);
        return bytes == null ? null : bytes.clone();
    }
}
