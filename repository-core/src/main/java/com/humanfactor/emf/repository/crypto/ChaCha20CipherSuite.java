package com.humanfactor.emf.repository.crypto;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** The ChaCha20-Poly1305 {@link CipherSuite} (spec §14.5) — the migration target for crypto agility. */
public final class ChaCha20CipherSuite implements CipherSuite {

    public static final String ID = "CHACHA20P1305";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public SecretKey generateKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("ChaCha20");
            generator.init(256);
            return generator.generateKey();
        } catch (Exception e) {
            throw new CipherException("generate ChaCha20 key", e);
        }
    }

    @Override
    public PayloadCipher newCipher(SecretKey key) {
        return new ChaCha20Poly1305PayloadCipher(key);
    }
}
