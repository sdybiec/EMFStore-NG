package com.humanfactor.emf.repository.crypto;

/**
 * A {@link PayloadCipher} whose key lives in an {@link HsmDevice} (spec §14.5): {@link #seal}/{@link #open}
 * delegate to the device by handle, so this object holds only a reference and a handle — never key
 * material. Lets HSM-held keys drop into the same encryption-at-rest path as any other cipher.
 */
public final class HsmPayloadCipher implements PayloadCipher {

    private final HsmDevice device;
    private final String keyHandle;

    public HsmPayloadCipher(HsmDevice device, String keyHandle) {
        this.device = device;
        this.keyHandle = keyHandle;
    }

    @Override
    public byte[] seal(byte[] plaintext) {
        return device.encrypt(keyHandle, plaintext);
    }

    @Override
    public byte[] open(byte[] sealed) {
        return device.decrypt(keyHandle, sealed);
    }
}
