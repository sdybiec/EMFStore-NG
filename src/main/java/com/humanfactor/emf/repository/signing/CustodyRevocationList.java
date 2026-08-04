package com.humanfactor.emf.repository.signing;

import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A revocation list for a chain of custody (spec §14.5): custodians (or individual hand-offs) that are no
 * longer trusted — a custodian later found compromised, or a transfer determined invalid after the fact. When
 * a {@link CustodyTransferChain} verifies a chain against a revocation list, any hand-off <em>made by</em> a
 * revoked custodian, or a revoked hand-off itself, is treated as failed — fail-closed — breaking the chain from
 * that point on, even though the signature is cryptographically intact. Revocation is a policy layer over the
 * cryptography, enforced against the list supplied at verification time (like a CRL / OCSP check).
 */
public final class CustodyRevocationList {

    private final Set<String> revokedCustodians = ConcurrentHashMap.newKeySet();
    private final Set<String> revokedTransfers = ConcurrentHashMap.newKeySet(); // base64 of the transfer signature

    /** Revokes {@code custodian}: every hand-off it signed is no longer trusted. Returns {@code this}. */
    public CustodyRevocationList revoke(String custodian) {
        revokedCustodians.add(custodian);
        return this;
    }

    /** Revokes a single hand-off by its signature. Returns {@code this}. */
    public CustodyRevocationList revokeTransfer(byte[] signature) {
        revokedTransfers.add(Base64.getEncoder().encodeToString(signature));
        return this;
    }

    public boolean isRevoked(String custodian) {
        return revokedCustodians.contains(custodian);
    }

    public boolean isTransferRevoked(byte[] signature) {
        return revokedTransfers.contains(Base64.getEncoder().encodeToString(signature));
    }
}
