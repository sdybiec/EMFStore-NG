package com.humanfactor.emf.repository.crypto;

import java.util.Map;

/**
 * Holds each tenant data key <em>wrapped</em> under the escrow key (spec §14.5, key recovery), keyed by
 * tenant and key generation. The vault only ever sees ciphertext — a wrapped key is useless without the
 * escrow recovery key — so it can live in ordinary, lower-trust storage separate from the operational
 * keyring. The default is {@link InMemoryEscrowVault}; a database- or object-store-backed vault drops in
 * behind the same interface.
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
