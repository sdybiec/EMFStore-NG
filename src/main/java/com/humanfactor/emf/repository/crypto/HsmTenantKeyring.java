package com.humanfactor.emf.repository.crypto;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@link TenantKeyring} whose per-tenant data keys live inside an {@link HsmDevice} (spec §14.5).
 * Application code — the keyring included — holds only an opaque key <em>handle</em> per tenant, never
 * the key, so {@link #cipherFor} returns an {@link HsmPayloadCipher} that seals and opens through the
 * device. Drops into the same seam as {@link InMemoryTenantKeyring}, so the repository encrypts at rest
 * with HSM-held keys without any change above the storage boundary.
 */
public final class HsmTenantKeyring implements TenantKeyring {

    private final HsmDevice device;
    private final Map<String, String> handles = new ConcurrentHashMap<>();

    public HsmTenantKeyring(HsmDevice device) {
        this.device = device;
    }

    /** Provisions {@code tenant} a fresh key inside the HSM and remembers its handle; returns {@code this}. */
    public HsmTenantKeyring withTenant(String tenant) {
        handles.put(tenant, device.generateKey());
        return this;
    }

    /** The opaque HSM handle for {@code tenant}'s key — a reference, never the key material. */
    public String handleFor(String tenant) {
        return required(tenant);
    }

    @Override
    public PayloadCipher cipherFor(String tenant) {
        return new HsmPayloadCipher(device, required(tenant));
    }

    private String required(String tenant) {
        String handle = handles.get(tenant);
        if (handle == null) {
            throw new CipherException("no HSM key for tenant: " + tenant, null);
        }
        return handle;
    }
}
