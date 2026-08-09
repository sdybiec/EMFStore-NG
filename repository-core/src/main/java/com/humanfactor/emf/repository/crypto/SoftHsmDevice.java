package com.humanfactor.emf.repository.crypto;

import javax.crypto.KeyGenerator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * An in-process software HSM (spec §14.5), the dependency-free stand-in for a PKCS#11 token or cloud
 * HSM. Keys live in a private map, addressed only by handle; {@link #encrypt}/{@link #decrypt} run the
 * AES-GCM inside the device (via an internal {@link AesGcmPayloadCipher} the caller never touches).
 * There is intentionally no method that returns key material — the boundary is the point.
 *
 * <p>{@link #destroyKey(String)} models decommissioning a device or shredding a key: once gone, data
 * sealed under it is unrecoverable, which is exactly what makes the key non-extractable meaningful — the
 * only copy ever lived here.
 */
public final class SoftHsmDevice implements HsmDevice {

    private static final int KEY_BITS = 256;

    private final Map<String, PayloadCipher> keys = new ConcurrentHashMap<>();

    @Override
    public String generateKey() {
        String handle = "hsm-" + UUID.randomUUID();
        keys.put(handle, new AesGcmPayloadCipher(generateAesKey()));
        return handle;
    }

    @Override
    public byte[] encrypt(String keyHandle, byte[] plaintext) {
        return device(keyHandle).seal(plaintext);
    }

    @Override
    public byte[] decrypt(String keyHandle, byte[] ciphertext) {
        return device(keyHandle).open(ciphertext);
    }

    @Override
    public boolean containsKey(String keyHandle) {
        return keys.containsKey(keyHandle);
    }

    /** Shreds the key at {@code keyHandle}: data sealed under it can no longer be decrypted. */
    public void destroyKey(String keyHandle) {
        keys.remove(keyHandle);
    }

    private PayloadCipher device(String keyHandle) {
        PayloadCipher cipher = keys.get(keyHandle);
        if (cipher == null) {
            throw new CipherException("no key in HSM for handle: " + keyHandle, null);
        }
        return cipher;
    }

    private static javax.crypto.SecretKey generateAesKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(KEY_BITS);
            return generator.generateKey();
        } catch (Exception e) {
            throw new CipherException("generate HSM key", e);
        }
    }
}
