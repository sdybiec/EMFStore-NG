package com.humanfactor.emf.repository.crypto;

import java.util.Map;

/**
 * Holds each tenant data key <em>wrapped</em> under the escrow key (spec §14.5, key recovery), keyed by
 * tenant and key generation. The vault only ever sees ciphertext — a wrapped key is useless without the
 * escrow recovery key — so it can live in ordinary, lower-trust storage separate from the operational
 * keyring.
 *
 * <p>{@code com.humanfactor.emf.repository.server.crypto.JdbcEscrowVault} is the durable implementation;
 * {@link InMemoryEscrowVault} is the dependency-free stand-in. Until the former was written this javadoc said a
 * database-backed vault "drops in behind the same interface" while none existed — true of the interface and
 * false of the system, which is the shape catalogued as {@code testing-the-apparatus.md} §2.17. An escrow copy
 * that does not outlive the process is not a recovery path: escrow is read when the operational keyring cannot
 * produce the key, which is by definition later than the deposit and usually after a restart.
 *
 * <p><b>An encrypted Vellum node does not use escrow at all</b>, and that is a decision rather than an omission:
 * it runs {@code DerivedTenantKeyring}, whose per-tenant key comes from the master secret and a stored salt, so
 * there is no wrapped copy to deposit and {@link #destroy} has nothing to destroy. {@code ServerLauncher} passes
 * a null vault for that reason and continues to. This seam serves the configuration escrow is written for — a
 * random per-tenant keyring armed with an {@link EscrowDepositor} — which is what
 * {@code KeyDisasterRecoveryDrillTest} drills.
 */
public interface EscrowVault {

    /** Deposits {@code wrappedKey} (a data key wrapped under the escrow key) for {@code tenant}/{@code generation}. */
    void deposit(String tenant, int generation, byte[] wrappedKey);

    /** The wrapped keys held for {@code tenant}, by generation (empty if none). */
    Map<Integer, byte[]> deposited(String tenant);

    /**
     * Destroys every wrapped key held for {@code tenant} (production-readiness PROD-10, crypto-shred delete).
     * A tenant-delete must remove the escrow copies too — an escrowed key is a recovery path, so leaving it
     * behind would mean the tenant is recoverable and therefore <em>not</em> deleted.
     */
    void destroy(String tenant);
}
