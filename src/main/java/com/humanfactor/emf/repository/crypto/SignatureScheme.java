package com.humanfactor.emf.repository.crypto;

import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;

/**
 * A digital-signature scheme for proving the authorship and integrity of a commit (spec §14.5): the signer
 * signs a message with its private key and any holder of the public key can verify it, so a signed commit is
 * both attributable and tamper-evident. The classical default is {@link EdDsaSignatureScheme} (Ed25519 /
 * Ed448); a lattice signature (ML-DSA) drops in behind the same seam, and {@link PostQuantumSignatureScheme}
 * combines two so a forgery requires breaking both.
 */
public interface SignatureScheme {

    /** A stable identifier for this scheme (e.g. {@code "EDDSA-Ed25519"}). */
    String id();

    /** Generates a signer key pair for this scheme. */
    KeyPair generateKeyPair();

    /** Signs {@code message} with the signer's private key. */
    byte[] sign(PrivateKey signer, byte[] message);

    /** Verifies a signature over {@code message} against the signer's public key; {@code false} if invalid. */
    boolean verify(PublicKey signer, byte[] message, byte[] signature);
}
