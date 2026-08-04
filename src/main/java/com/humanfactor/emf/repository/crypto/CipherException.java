package com.humanfactor.emf.repository.crypto;

/**
 * Thrown when a {@link PayloadCipher} cannot open a sealed payload (spec §14.5): the wrong key, a
 * corrupted blob, or a tampered ciphertext an authenticated cipher refuses to trust. Unchecked, so
 * it surfaces cleanly through the persistence seam it decorates.
 */
public final class CipherException extends RuntimeException {

    public CipherException(String message, Throwable cause) {
        super(message, cause);
    }
}
