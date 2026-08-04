package com.humanfactor.emf.repository.crypto;

/**
 * Maps a tenant to the {@link PayloadCipher} that seals and opens <em>that tenant's</em> data at rest
 * (spec §14.5) — the envelope-encryption seam a KMS would sit behind. Each tenant gets a distinct data
 * key, so one tenant's ciphertext is unreadable with another tenant's key: encryption at rest is drawn
 * per tenant, not per server.
 *
 * <p>The default is {@link InMemoryTenantKeyring} (keys generated and held in memory); a
 * KMS/HSM-backed keyring drops in behind the same interface.
 */
public interface TenantKeyring {

    /**
     * The cipher for {@code tenant}'s data. Throws {@link CipherException} if the tenant has no key —
     * a tenant with no key can have no plaintext at rest, which is the safe default.
     */
    PayloadCipher cipherFor(String tenant);
}
