package com.humanfactor.emf.repository.crypto;

import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

/**
 * A post-quantum-oriented {@link CipherSuite} (spec §14.5): the {@link CipherSuite} the crypto-agility layer
 * promised, so the Gutenberg library can migrate to a quantum-hardened algorithm without the repository
 * changing. It seals under a {@link HybridPayloadCipher} — an AES-256-GCM leg cascaded with a
 * ChaCha20-Poly1305 leg — so an adversary must break both to recover plaintext (a "harvest now, decrypt
 * later" defence: even if one primitive is later weakened, including by a quantum attack, the other still
 * protects the data).
 *
 * <p>The two leg keys are derived from one stored data key by HKDF-Expand (HMAC-SHA-256) under distinct
 * labels, so the keyring still holds a single {@link SecretKey} per generation and the derivation is
 * deterministic — a cipher rebuilt from the same key opens what an earlier instance sealed. Both legs use
 * 256-bit keys, already Grover-resistant; the seam is the point: when the platform ships a lattice KEM/AEAD
 * (ML-KEM), it replaces a leg here and drops in behind the same {@link CipherSuite} interface.
 */
public final class PostQuantumCipherSuite implements CipherSuite {

    public static final String ID = "PQ-HYBRID-AESGCM-CHACHA20";

    private static final byte[] AES_LABEL = "vellum/pq-hybrid/aes-gcm/v1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] CHACHA_LABEL = "vellum/pq-hybrid/chacha20/v1".getBytes(StandardCharsets.UTF_8);

    @Override
    public String id() {
        return ID;
    }

    @Override
    public SecretKey generateKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(256);
            return generator.generateKey();
        } catch (Exception e) {
            throw new CipherException("generate hybrid data key", e);
        }
    }

    @Override
    public PayloadCipher newCipher(SecretKey key) {
        SecretKey aesKey = new SecretKeySpec(derive(key, AES_LABEL), "AES");
        SecretKey chachaKey = new SecretKeySpec(derive(key, CHACHA_LABEL), "ChaCha20");
        return new HybridPayloadCipher(new AesGcmPayloadCipher(aesKey), new ChaCha20Poly1305PayloadCipher(chachaKey));
    }

    /** HKDF-Expand (single 32-byte block) of the data key under {@code label} — deterministic per key+label. */
    private static byte[] derive(SecretKey key, byte[] label) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getEncoded(), "HmacSHA256"));
            mac.update(label);
            return mac.doFinal(new byte[]{0x01}); // HKDF-Expand counter for a one-block (256-bit) output
        } catch (Exception e) {
            throw new CipherException("derive hybrid leg key", e);
        }
    }
}
