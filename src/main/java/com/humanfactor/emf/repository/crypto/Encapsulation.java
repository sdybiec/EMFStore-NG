package com.humanfactor.emf.repository.crypto;

import javax.crypto.SecretKey;

/**
 * The output of a {@link KeyEncapsulation#encapsulate} (spec §14.5): the KEM {@code ciphertext} to send to
 * the recipient, and the {@code sharedSecret} both sides derive from it. The recipient recovers the same
 * secret by {@link KeyEncapsulation#decapsulate}-ing the ciphertext with its private key; the secret then
 * keys an AEAD that wraps the actual data key (the KEM/DEM envelope).
 */
public record Encapsulation(byte[] ciphertext, SecretKey sharedSecret) {
}
