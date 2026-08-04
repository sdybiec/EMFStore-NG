package com.humanfactor.emf.repository.crypto;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory {@link TenantKeyring} (spec §14.5): holds one AES data key per tenant, each wrapped in an
 * {@link AesGcmPayloadCipher}. A dependency-free stand-in for a KMS-backed keyring — the keys are
 * generated with a {@link KeyGenerator} and kept in a map, but the seam is identical, so a production
 * deployment swaps in a keyring that fetches wrapped data keys from a real key-management service.
 */
public final class InMemoryTenantKeyring implements TenantKeyring {

    private static final int KEY_BITS = 256; // AES-256 data keys

    private final Map<String, PayloadCipher> ciphers = new ConcurrentHashMap<>();

    /** Generates and registers a fresh data key for {@code tenant}; returns {@code this} for chaining. */
    public InMemoryTenantKeyring withTenant(String tenant) {
        ciphers.put(tenant, new AesGcmPayloadCipher(generateKey()));
        return this;
    }

    /** Registers {@code tenant} under a caller-supplied key (e.g. one unwrapped from a KMS). */
    public InMemoryTenantKeyring withTenant(String tenant, SecretKey key) {
        ciphers.put(tenant, new AesGcmPayloadCipher(key));
        return this;
    }

    @Override
    public PayloadCipher cipherFor(String tenant) {
        PayloadCipher cipher = ciphers.get(tenant);
        if (cipher == null) {
            throw new CipherException("no data key for tenant: " + tenant, null);
        }
        return cipher;
    }

    private static SecretKey generateKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(KEY_BITS);
            return generator.generateKey();
        } catch (Exception e) {
            throw new CipherException("generate data key", e);
        }
    }
}
