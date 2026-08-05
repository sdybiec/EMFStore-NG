package com.humanfactor.emf.repository.crypto;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory {@link EscrowVault} (spec §14.5): a map of tenant → generation → wrapped data key. A
 * dependency-free stand-in for a durable escrow store — the entries are only ciphertext, so the seam is
 * identical to a production vault backed by a database or object store the recovery custodian can reach.
 */
public final class InMemoryEscrowVault implements EscrowVault {

    private final Map<String, Map<Integer, byte[]>> wrapped = new ConcurrentHashMap<>();

    @Override
    public void deposit(String tenant, int generation, byte[] wrappedKey) {
        wrapped.computeIfAbsent(tenant, t -> new ConcurrentHashMap<>()).put(generation, wrappedKey.clone());
    }

    @Override
    public Map<Integer, byte[]> deposited(String tenant) {
        return new LinkedHashMap<>(wrapped.getOrDefault(tenant, Map.of()));
    }

    @Override
    public void destroy(String tenant) {
        wrapped.remove(tenant); // the wrapped copies are gone — no recovery path remains
    }
}
