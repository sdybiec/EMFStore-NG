package com.humanfactor.emf.repository.crypto;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.Arrays;

/**
 * A hybrid, post-quantum-oriented key-encapsulation mechanism (spec §14.5): the KEM counterpart to
 * {@link PostQuantumCipherSuite}, protecting the <em>data key</em> (the asymmetric layer a quantum computer
 * attacks) rather than the payload. It runs two independent KEMs and combines their shared secrets, so an
 * adversary must break <em>both</em> to recover the wrapping key — the same hybrid pattern TLS 1.3 uses for
 * X25519+ML-KEM. Here both legs are Diffie-Hellman KEMs (X25519 as the classical leg, X448 standing in for a
 * lattice KEM on a JDK without ML-KEM); a real ML-KEM drops into the second leg behind the {@link KeyEncapsulation}
 * seam.
 *
 * <p>The combined secret keys an AES-GCM wrap of the data key ({@link #wrapKey}/{@link #unwrapKey}) — the
 * KEM/DEM envelope escrow and key transport can carry in place of a classical-only wrap.
 */
public final class PostQuantumKeyEncapsulation {

    /** A recipient's two-leg public key (classical + PQ). */
    public record HybridPublicKey(PublicKey classical, PublicKey pq) {
    }

    /** A recipient's two-leg key pair; the encapsulator needs only {@link #publicKey()}. */
    public record HybridKeyPair(KeyPair classical, KeyPair pq) {
        public HybridPublicKey publicKey() {
            return new HybridPublicKey(classical.getPublic(), pq.getPublic());
        }
    }

    private final KeyEncapsulation classical;
    private final KeyEncapsulation pq;

    public PostQuantumKeyEncapsulation() {
        this(new DhKemKeyEncapsulation("X25519"), new DhKemKeyEncapsulation("X448"));
    }

    public PostQuantumKeyEncapsulation(KeyEncapsulation classical, KeyEncapsulation pq) {
        this.classical = classical;
        this.pq = pq;
    }

    public String id() {
        return "HYBRID-KEM(" + classical.id() + "+" + pq.id() + ")";
    }

    public HybridKeyPair generateKeyPair() {
        return new HybridKeyPair(classical.generateKeyPair(), pq.generateKeyPair());
    }

    /** Encapsulates a shared secret to both legs; the combined secret needs both to reconstruct. */
    public Encapsulation encapsulate(HybridPublicKey recipient) {
        Encapsulation c = classical.encapsulate(recipient.classical());
        Encapsulation q = pq.encapsulate(recipient.pq());
        byte[] ciphertext = concat(c.ciphertext(), q.ciphertext());
        return new Encapsulation(ciphertext, combine(c.sharedSecret(), q.sharedSecret()));
    }

    /** Recovers the combined secret; a wrong (or missing) key on either leg yields the wrong secret. */
    public SecretKey decapsulate(HybridKeyPair recipient, byte[] ciphertext) {
        byte[][] parts = split(ciphertext);
        SecretKey c = classical.decapsulate(recipient.classical().getPrivate(), parts[0]);
        SecretKey q = pq.decapsulate(recipient.pq().getPrivate(), parts[1]);
        return combine(c, q);
    }

    /** Wraps {@code dataKey} for {@code recipient}: encapsulate a secret, then AES-GCM-seal the key under it. */
    public byte[] wrapKey(HybridPublicKey recipient, SecretKey dataKey) {
        Encapsulation e = encapsulate(recipient);
        byte[] sealed = new AesGcmPayloadCipher(e.sharedSecret()).seal(dataKey.getEncoded());
        return concat(e.ciphertext(), sealed);
    }

    /** Unwraps a data key produced by {@link #wrapKey}; throws {@link CipherException} without both leg keys. */
    public SecretKey unwrapKey(HybridKeyPair recipient, byte[] envelope) {
        byte[][] parts = split(envelope);
        SecretKey kek = decapsulate(recipient, parts[0]);
        return new SecretKeySpec(new AesGcmPayloadCipher(kek).open(parts[1]), "AES");
    }

    private static SecretKey combine(SecretKey first, SecretKey second) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec("vellum/hybrid-kem/v1".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(first.getEncoded());
            mac.update(second.getEncoded());
            return new SecretKeySpec(mac.doFinal(), "AES");
        } catch (Exception e) {
            throw new CipherException("combine hybrid KEM secrets", e);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(lengthPrefix(a.length));
            out.write(a);
            out.write(lengthPrefix(b.length));
            out.write(b);
            return out.toByteArray();
        } catch (Exception e) {
            throw new CipherException("frame hybrid KEM ciphertext", e);
        }
    }

    private static byte[][] split(byte[] framed) {
        int a = readLength(framed, 0);
        int aStart = 4;
        int bLenAt = aStart + a;
        int b = readLength(framed, bLenAt);
        int bStart = bLenAt + 4;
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
