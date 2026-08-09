package com.humanfactor.emf.repository.crypto;

import java.io.ByteArrayOutputStream;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.Arrays;

/**
 * A hybrid, post-quantum-oriented digital signature (spec §14.5): the signature counterpart to the hybrid
 * cipher suite and KEM, hardening the <em>authenticity</em> of a commit. It signs with two independent
 * schemes and a signature verifies only if <em>both</em> halves verify — the dual-signature (composite)
 * pattern — so a forger must break both schemes: if one is later broken (a quantum attack on the classical
 * curve), commits are still unforgeable while the other stands. Here both legs are EdDSA (Ed25519 classical,
 * Ed448 standing in for a lattice ML-DSA on a JDK without one); a real ML-DSA drops into the second leg
 * behind the {@link SignatureScheme} seam.
 */
public final class PostQuantumSignatureScheme {

    /** A signer's two-scheme public key. Serializable so it can travel in a portable custody bundle. */
    public record HybridPublicKey(PublicKey classical, PublicKey pq) implements java.io.Serializable {
    }

    /** A signer's two-scheme key pair; a verifier needs only {@link #publicKey()}. */
    public record HybridKeyPair(KeyPair classical, KeyPair pq) {
        public HybridPublicKey publicKey() {
            return new HybridPublicKey(classical.getPublic(), pq.getPublic());
        }
    }

    private final SignatureScheme classical;
    private final SignatureScheme pq;

    public PostQuantumSignatureScheme() {
        this(new EdDsaSignatureScheme("Ed25519"), new EdDsaSignatureScheme("Ed448"));
    }

    public PostQuantumSignatureScheme(SignatureScheme classical, SignatureScheme pq) {
        this.classical = classical;
        this.pq = pq;
    }

    public String id() {
        return "HYBRID-SIG(" + classical.id() + "+" + pq.id() + ")";
    }

    public HybridKeyPair generateKeyPair() {
        return new HybridKeyPair(classical.generateKeyPair(), pq.generateKeyPair());
    }

    /** Signs {@code message} under both schemes; the two signatures travel together. */
    public byte[] sign(HybridKeyPair signer, byte[] message) {
        byte[] classicalSig = classical.sign(signer.classical().getPrivate(), message);
        byte[] pqSig = pq.sign(signer.pq().getPrivate(), message);
        return concat(classicalSig, pqSig);
    }

    /** Verifies both halves; {@code false} unless the classical <em>and</em> the PQ signature are valid. */
    public boolean verify(HybridPublicKey signer, byte[] message, byte[] signature) {
        byte[][] parts;
        try {
            parts = split(signature);
        } catch (RuntimeException malformed) {
            return false;
        }
        return classical.verify(signer.classical(), message, parts[0])
                && pq.verify(signer.pq(), message, parts[1]);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(lengthPrefix(a.length));
        out.writeBytes(a);
        out.writeBytes(lengthPrefix(b.length));
        out.writeBytes(b);
        return out.toByteArray();
    }

    private static byte[][] split(byte[] framed) {
        int a = readLength(framed, 0);
        int aStart = 4;
        int bLenAt = aStart + a;
        int b = readLength(framed, bLenAt);
        int bStart = bLenAt + 4;
        if (bStart + b != framed.length) {
            throw new IllegalArgumentException("malformed hybrid signature");
        }
        return new byte[][]{
                Arrays.copyOfRange(framed, aStart, aStart + a),
                Arrays.copyOfRange(framed, bStart, bStart + b),
        };
    }

    private static byte[] lengthPrefix(int length) {
        return new byte[]{
                (byte) (length >>> 24), (byte) (length >>> 16), (byte) (length >>> 8), (byte) length,
        };
    }

    private static int readLength(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }
}
