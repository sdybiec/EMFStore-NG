package com.humanfactor.emf.repository.crypto;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;

/**
 * An Edwards-curve {@link SignatureScheme} (Ed25519 or Ed448), JCE-only — the classical signature the
 * signed-commit story uses, and the stand-in for a lattice signature (ML-DSA) in the hybrid on a JDK without
 * one. EdDSA is deterministic (RFC 8032), so signing the same commit twice yields the same signature.
 */
public final class EdDsaSignatureScheme implements SignatureScheme {

    private final String curve; // "Ed25519" or "Ed448"

    public EdDsaSignatureScheme(String curve) {
        this.curve = curve;
    }

    @Override
    public String id() {
        return "EDDSA-" + curve;
    }

    @Override
    public KeyPair generateKeyPair() {
        try {
            return KeyPairGenerator.getInstance(curve).generateKeyPair();
        } catch (Exception e) {
            throw new CipherException("generate " + curve + " key pair", e);
        }
    }

    @Override
    public byte[] sign(PrivateKey signer, byte[] message) {
        try {
            Signature signature = Signature.getInstance(curve);
            signature.initSign(signer);
            signature.update(message);
            return signature.sign();
        } catch (Exception e) {
            throw new CipherException("sign under " + id(), e);
        }
    }

    @Override
    public boolean verify(PublicKey signer, byte[] message, byte[] signatureBytes) {
        try {
            Signature signature = Signature.getInstance(curve);
            signature.initVerify(signer);
            signature.update(message);
            return signature.verify(signatureBytes);
        } catch (GeneralSecurityException e) {
            // A malformed or wrong-scheme signature is simply invalid, not an error to propagate.
            return false;
        }
    }
}
