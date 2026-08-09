package com.humanfactor.emf.repository.crypto;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** The AES-256-GCM {@link CipherSuite} (spec §14.5) — the default encryption-at-rest algorithm. */
public final class AesGcmCipherSuite implements CipherSuite {

    public static final String ID = "AESGCM256";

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
            throw new CipherException("generate AES key", e);
        }
    }

    @Override
    public PayloadCipher newCipher(SecretKey key) {
        return new AesGcmPayloadCipher(key);
    }
}
