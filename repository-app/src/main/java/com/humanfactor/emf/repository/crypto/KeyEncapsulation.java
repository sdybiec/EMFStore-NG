package com.humanfactor.emf.repository.crypto;

import javax.crypto.SecretKey;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;

/**
 * A key-encapsulation mechanism (KEM) for protecting a data key under a recipient's public key (spec §14.5).
 * Unlike direct public-key encryption, a KEM produces a fresh shared secret plus a ciphertext: the
 * encapsulator holds only the public key, and the recipient recovers the same secret from the ciphertext with
 * its private key. That secret keys an AEAD that wraps the data key — the KEM/DEM envelope escrow and key
 * transport use.
 *
 * <p>The classical default is {@link DhKemKeyEncapsulation} (X25519/X448 Diffie-Hellman KEM); a lattice KEM
 * (ML-KEM) drops in behind the same seam, and {@link PostQuantumKeyEncapsulation} combines the two so a break
 * of either alone is not catastrophic.
 */
public interface KeyEncapsulation {

    /** A stable identifier for this KEM (e.g. {@code "DHKEM-X25519"}). */
    String id();

    /** Generates a recipient key pair for this KEM. */
    KeyPair generateKeyPair();

    /** Encapsulates a fresh shared secret to {@code recipientPublic}, returning it plus the KEM ciphertext. */
    Encapsulation encapsulate(PublicKey recipientPublic);

    /** Recovers the shared secret from a KEM {@code ciphertext} using the recipient's private key. */
    SecretKey decapsulate(PrivateKey recipientPrivate, byte[] ciphertext);
}
