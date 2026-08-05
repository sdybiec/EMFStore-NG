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

    /**
     * Crypto-shreds {@code tenant} (production-readiness PROD-10): destroys <b>every</b> key generation so the
     * tenant's encrypted-at-rest history becomes permanently unreadable — irreversible deletion without
     * mutating the append-only log. After this, {@link #cipherFor} throws for the tenant (no key ⇒ no
     * plaintext). Escrow copies must be destroyed separately (see {@code EscrowVault.destroy}).
     *
     * <p>The default refuses: a keyring must opt in. An HSM-backed keyring shreds by deleting the tenant's HSM
     * key — an HSM operation a deployer wires — so it overrides this with that call.
     */
    default void shred(String tenant) {
        throw new UnsupportedOperationException("this keyring does not support crypto-shred delete");
    }
}
