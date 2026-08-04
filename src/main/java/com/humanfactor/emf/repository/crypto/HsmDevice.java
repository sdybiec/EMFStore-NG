package com.humanfactor.emf.repository.crypto;

/**
 * A hardware-security-module boundary (spec §14.5): key material is generated and used <em>inside</em>
 * the device and is referenced from application code only by an opaque <em>handle</em> — there is
 * deliberately no operation that exports a raw key. Encryption and decryption are performed by the
 * device, so plaintext keys never cross into the JVM heap.
 *
 * <p>The default is {@link SoftHsmDevice} (an in-process software simulation); a production deployment
 * binds this seam to a PKCS#11 token or a cloud KMS/HSM behind the same interface.
 */
public interface HsmDevice {

    /** Generates a fresh key inside the device and returns its opaque handle (never the key itself). */
    String generateKey();

    /** Encrypts {@code plaintext} under the key named by {@code keyHandle}, inside the device. */
    byte[] encrypt(String keyHandle, byte[] plaintext);

    /** Decrypts a blob produced by {@link #encrypt}; throws {@link CipherException} if it can't. */
    byte[] decrypt(String keyHandle, byte[] ciphertext);

    /** Whether the device currently holds a key for {@code keyHandle}. */
    boolean containsKey(String keyHandle);
}
