package com.humanfactor.emf.repository.crypto;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Authenticated encryption at rest with AES-GCM (spec §14.5), JCE-only — no third-party dependency.
 * Each {@link #seal(byte[])} draws a fresh 96-bit nonce, prepends it to the ciphertext, and appends
 * GCM's 128-bit authentication tag; {@link #open(byte[])} verifies that tag, so a payload sealed
 * under a different key or altered after sealing is rejected with {@link CipherException} rather than
 * decrypted to garbage. A cipher instance is bound to one {@link SecretKey} — one tenant's data key.
 */
public final class AesGcmPayloadCipher implements PayloadCipher {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;   // 96-bit nonce, the GCM-recommended size
    private static final int TAG_BITS = 128;     // full-strength authentication tag

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public AesGcmPayloadCipher(SecretKey key) {
        this.key = key;
    }

    @Override
    public byte[] seal(byte[] plaintext) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            byte[] ciphertext = cipher.doFinal(plaintext);

            byte[] sealed = new byte[NONCE_BYTES + ciphertext.length];
            System.arraycopy(nonce, 0, sealed, 0, NONCE_BYTES);
            System.arraycopy(ciphertext, 0, sealed, NONCE_BYTES, ciphertext.length);
            return sealed;
        } catch (Exception e) {
            throw new CipherException("seal payload", e);
        }
    }

    @Override
    public byte[] open(byte[] sealed) {
        if (sealed.length < NONCE_BYTES) {
            throw new CipherException("sealed payload too short", null);
        }
        try {
            byte[] nonce = Arrays.copyOfRange(sealed, 0, NONCE_BYTES);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            return cipher.doFinal(sealed, NONCE_BYTES, sealed.length - NONCE_BYTES);
        } catch (Exception e) {
            // AEADBadTagException (wrong key / tampering) and any other failure surface uniformly —
            // the caller learns only that the blob could not be opened, not why.
            throw new CipherException("open payload", e);
        }
    }
}
