package com.humanfactor.emf.repository.crypto;

import javax.crypto.SecretKey;

/**
 * A named cryptographic algorithm the encryption-at-rest layer can seal under (spec §14.5, crypto
 * agility). A suite knows how to mint a key appropriate for itself and how to build a {@link PayloadCipher}
 * from one, so the keyring is not wired to any single algorithm: a generation can be provisioned under
 * whichever suite is current, and migrating to a new algorithm is just rotating to a generation that uses a
 * different suite. Defaults are {@link AesGcmCipherSuite} and {@link ChaCha20CipherSuite}; a post-quantum
 * or vendor suite drops in behind the same interface.
 */
public interface CipherSuite {

    /** A stable short identifier for this suite (e.g. {@code "AESGCM256"}), used to name it in logs/keyrings. */
    String id();

    /** Generates a fresh key appropriate for this suite. */
    SecretKey generateKey();

    /** Builds a {@link PayloadCipher} that seals/opens under this suite with {@code key}. */
    PayloadCipher newCipher(SecretKey key);
}
