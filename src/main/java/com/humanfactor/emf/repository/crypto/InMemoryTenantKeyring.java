package com.humanfactor.emf.repository.crypto;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory {@link TenantKeyring} (spec §14.5) with key rotation: holds a set of AES data-key
 * <em>generations</em> per tenant and always seals under the current generation, while keeping older
 * generations available to open data written before a rotation. A dependency-free stand-in for a
 * KMS-backed keyring — keys are generated with a {@link KeyGenerator} and kept in memory — but the seam
 * is identical, so a production deployment swaps in a keyring whose rotation calls a real key-management
 * service.
 *
 * <p>Rotation is per tenant: {@link #rotate(String)} advances one tenant's current generation without
 * touching any other's. After a re-encryption pass has re-sealed a tenant's data under the current key,
 * {@link #retireOldKeys(String)} drops the superseded generations so a compromised old key can no longer
 * open anything.
 */
public final class InMemoryTenantKeyring implements TenantKeyring {

    private static final int KEY_BITS = 256; // AES-256 data keys

    private static final class KeySet {
        final Map<Integer, SecretKey> keys = new LinkedHashMap<>();
        final java.util.Set<Integer> revoked = new java.util.LinkedHashSet<>();
        int current;
    }

    private final Map<String, KeySet> tenants = new ConcurrentHashMap<>();
    private EscrowDepositor escrowDepositor;
    private EscrowVault escrowVault;

    /**
     * Escrows every data key this keyring mints (spec §14.5): each generated key is wrapped under the
     * escrow key and deposited in {@code vault}, so a lost keyring can be rebuilt by an
     * {@link EscrowRecoveryAgent}. Any keys already on the ring when escrow is armed are deposited too, so
     * ordering with {@link #withTenant(String)} does not matter. Returns {@code this} for chaining.
     */
    public InMemoryTenantKeyring withEscrow(EscrowDepositor depositor, EscrowVault vault) {
        this.escrowDepositor = depositor;
        this.escrowVault = vault;
        tenants.forEach((tenant, set) -> set.keys.forEach((generation, key) -> escrow(tenant, generation, key)));
        return this;
    }

    /** Generates and registers a first-generation data key for {@code tenant}; returns {@code this}. */
    public InMemoryTenantKeyring withTenant(String tenant) {
        return withTenant(tenant, generateKey());
    }

    /** Registers {@code tenant}'s first-generation key from a caller-supplied key (e.g. from a KMS). */
    public InMemoryTenantKeyring withTenant(String tenant, SecretKey key) {
        KeySet set = new KeySet();
        set.keys.put(1, key);
        set.current = 1;
        tenants.put(tenant, set);
        escrow(tenant, 1, key);
        return this;
    }

    /**
     * Installs a known key at a specific generation without minting a new one — the primitive an
     * {@link EscrowRecoveryAgent} uses to rebuild a keyring from escrow. Advances {@code current} to the
     * highest restored generation. Not itself re-escrowed (the key is already in the vault it came from).
     */
    public InMemoryTenantKeyring restoreGeneration(String tenant, int generation, SecretKey key) {
        KeySet set = tenants.computeIfAbsent(tenant, t -> new KeySet());
        set.keys.put(generation, key);
        if (generation > set.current) {
            set.current = generation;
        }
        return this;
    }

    /**
     * Rotates {@code tenant} to a fresh data key: a new generation becomes current (so new writes seal
     * under it), while the previous generations stay on the ring to open already-stored data.
     */
    public InMemoryTenantKeyring rotate(String tenant) {
        KeySet set = required(tenant);
        int next = set.current + 1;
        SecretKey key = generateKey();
        set.keys.put(next, key);
        set.current = next;
        escrow(tenant, next, key);
        return this;
    }

    /**
     * Drops every generation but the current one for {@code tenant}. Safe only after the tenant's data has
     * been re-encrypted under the current key — otherwise any blob still sealed under an older generation
     * becomes unopenable ({@link CipherException} on read).
     */
    public InMemoryTenantKeyring retireOldKeys(String tenant) {
        KeySet set = required(tenant);
        set.keys.keySet().removeIf(generation -> generation != set.current);
        return this;
    }

    /** How many key generations {@code tenant} currently has on the ring (current + retained). */
    public int generations(String tenant) {
        return required(tenant).keys.size();
    }

    /**
     * Revokes {@code generation} of {@code tenant} as compromised (spec §14.5): from now on the keyring
     * refuses to open any blob sealed under it — failing closed with {@link KeyRevokedException} even if the
     * key is still present. The <em>current</em> generation cannot be revoked (there would be nothing left to
     * seal with); the emergency runbook is to {@link #rotate(String) rotate} to a fresh key first, so
     * revocation always targets a non-current generation. Returns {@code this} for chaining.
     */
    public InMemoryTenantKeyring revoke(String tenant, int generation) {
        KeySet set = required(tenant);
        if (generation == set.current) {
            throw new IllegalStateException(
                    "rotate to a fresh key before revoking the current generation " + generation);
        }
        set.revoked.add(generation);
        return this;
    }

    /** The generations of {@code tenant} that have been revoked as compromised. */
    public java.util.Set<Integer> revokedGenerations(String tenant) {
        return java.util.Set.copyOf(required(tenant).revoked);
    }

    @Override
    public PayloadCipher cipherFor(String tenant) {
        KeySet set = required(tenant);
        Map<Integer, PayloadCipher> byGeneration = new LinkedHashMap<>();
        set.keys.forEach((generation, key) -> byGeneration.put(generation, new AesGcmPayloadCipher(key)));
        return new VersionedPayloadCipher(byGeneration, set.current, set.revoked);
    }

    private void escrow(String tenant, int generation, SecretKey key) {
        if (escrowDepositor != null && escrowVault != null) {
            escrowVault.deposit(tenant, generation, escrowDepositor.wrap(key));
        }
    }

    private KeySet required(String tenant) {
        KeySet set = tenants.get(tenant);
        if (set == null) {
            throw new CipherException("no data key for tenant: " + tenant, null);
        }
        return set;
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
