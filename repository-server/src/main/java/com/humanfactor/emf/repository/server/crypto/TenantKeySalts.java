package com.humanfactor.emf.repository.server.crypto;

/**
 * The per-tenant salt a {@link DerivedTenantKeyring} derives that tenant's data key from, and destroys to
 * crypto-shred it (production-readiness PROD-10).
 *
 * <p><b>Why a salt store exists at all.</b> Crypto-shred needs two properties that pull against each other: the
 * key must survive a restart, or the encrypted history is lost by accident rather than by decision; and the key
 * must become <em>unrecoverable</em> on demand, or "delete" is a bookkeeping change. Every {@code TenantKeyring}
 * in this repository before now held its keys in a map, so it had neither: a restart destroyed every tenant's
 * data, and a shred lasted only until the next boot.
 *
 * <p>Deriving the key from a master secret alone would fix durability and break shred — anyone holding the
 * master could re-derive what was supposedly destroyed. Splitting the derivation across a long-lived master
 * secret and a <b>per-tenant random salt stored here</b> gives both: the key is reproducible for as long as the
 * salt exists, and permanently gone the moment it does not. The master secret is not sufficient to recover it,
 * which is the property the word "shred" is claiming.
 *
 * <p>Implementations must treat a salt as write-once: re-generating one for a tenant that already has data
 * would silently render that data unreadable, which is the same outcome as a shred without the decision.
 */
public interface TenantKeySalts {

    /**
     * The salt for {@code tenant}, generating and durably storing one on first use. Returns the same bytes for
     * the life of the tenant.
     *
     * @throws ShreddedTenantException if the tenant has been shredded — a shredded tenant must never silently
     *                                 acquire a fresh salt, because that would present an empty, readable
     *                                 tenant where a deliberately unreadable one is expected
     */
    byte[] saltFor(String tenant);

    /** Whether {@code tenant} currently has a salt (and so a derivable key). */
    boolean exists(String tenant);

    /**
     * Whether {@code tenant} has been shredded. Distinct from {@code !exists(tenant)}, which is also true of a
     * tenant nobody has provisioned yet: the launcher needs the difference so that re-listing a deleted tenant
     * in {@code vellum.tenants} does not resurrect it as ACTIVE over data its key can no longer open.
     */
    boolean shredded(String tenant);

    /**
     * Destroys {@code tenant}'s salt and records the shred, permanently. After this the tenant's key cannot be
     * derived by anyone, including the holder of the master secret, and {@link #saltFor} refuses rather than
     * minting a replacement.
     */
    void destroy(String tenant);
}
