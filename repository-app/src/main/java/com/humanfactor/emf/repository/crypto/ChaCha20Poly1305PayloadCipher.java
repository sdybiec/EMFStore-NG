package com.humanfactor.emf.repository.crypto;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Authenticated encryption at rest with ChaCha20-Poly1305 (spec §14.5), JCE-only — the second
 * algorithm the crypto-agility layer can migrate to, structurally identical to
 * {@link AesGcmPayloadCipher} but a different cipher family. Each {@link #seal(byte[])} draws a fresh
 * 96-bit nonce, prepends it, and appends Poly1305's authentication tag; {@link #open(byte[])} verifies
 * that tag, rejecting a wrong key or altered blob with {@link CipherException}.
 */
public final class ChaCha20Poly1305PayloadCipher implements PayloadCipher {

    private static final String TRANSFORMATION = "ChaCha20-Poly1305";
    private static final int NONCE_BYTES = 12;

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public ChaCha20Poly1305PayloadCipher(SecretKey key) {
        this.key = key;
    }

    @Override
    public byte[] seal(byte[] plaintext) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(nonce));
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
            cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(nonce));
            return cipher.doFinal(sealed, NONCE_BYTES, sealed.length - NONCE_BYTES);
        } catch (Exception e) {
            throw new CipherException("open payload", e);
        }
    }
}
