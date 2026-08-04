package com.humanfactor.emf.repository.crypto;

/**
 * Seals and opens an opaque byte payload (spec §14.5, encryption at rest). An instance is bound to a
 * single key — one tenant's data key — so it never sees another tenant's plaintext. The default
 * production implementation is {@link AesGcmPayloadCipher} (authenticated AES-GCM); a KMS- or
 * HSM-backed cipher drops in behind the same seam.
 *
 * <p>Authenticated encryption is the contract: {@link #open(byte[])} must throw
 * {@link CipherException} — never return wrong-but-plausible bytes — when the ciphertext was sealed
 * under a different key or altered after sealing.
 */
public interface PayloadCipher {

    /** Encrypts {@code plaintext} into a self-describing sealed blob (carrying its own nonce). */
    byte[] seal(byte[] plaintext);

    /** Decrypts a blob produced by {@link #seal(byte[])}; throws {@link CipherException} if it can't. */
    byte[] open(byte[] sealed);
}
