package com.humanfactor.emf.repository.server.crypto;

import java.security.SecureRandom;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The single-node, non-durable {@link TenantKeySalts} — for a standalone in-memory node, where the versions
 * themselves do not survive a restart either, so a salt that does not outlive the process loses nothing.
 *
 * <p>It is deliberately <em>not</em> the fleet default. A durable store with non-durable salts is the
 * configuration that makes encryption at rest a data-loss feature, and {@code ServerLauncher} pairs the salt
 * store to the persistence provider so the two cannot disagree.
 */
public final class InMemoryTenantKeySalts implements TenantKeySalts {

    private static final int SALT_BYTES = 32;

    private final Map<String, byte[]> salts = new ConcurrentHashMap<>();
    private final Set<String> shredded = ConcurrentHashMap.newKeySet();
    private final SecureRandom random = new SecureRandom();

    @Override
    public byte[] saltFor(String tenant) {
        if (shredded.contains(tenant)) {
            throw new ShreddedTenantException(tenant);
        }
        return salts.computeIfAbsent(tenant, t -> {
            byte[] salt = new byte[SALT_BYTES];
            random.nextBytes(salt);
            return salt;
        }).clone();
    }

    @Override
    public boolean exists(String tenant) {
        return salts.containsKey(tenant);
    }

    @Override
    public boolean shredded(String tenant) {
        return shredded.contains(tenant);
    }

    @Override
    public void destroy(String tenant) {
        byte[] salt = salts.remove(tenant);
        if (salt != null) {
            java.util.Arrays.fill(salt, (byte) 0);
        }
        shredded.add(tenant); // the tombstone: a shredded tenant never gets a fresh salt
    }
}
