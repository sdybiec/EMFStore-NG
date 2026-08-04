package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.crypto.TenantKeyring;
import com.humanfactor.emf.repository.version.Version;

import java.util.function.Function;

/**
 * A {@link VersionCodec} that seals a base codec's bytes with the caller tenant's data key (spec
 * §14.5, per-tenant encryption at rest). It resolves the project's tenant, asks the {@link TenantKeyring}
 * for that tenant's cipher, and seals on the way to storage / opens on the way back — so what a
 * byte-backed {@link PersistenceProvider} writes is ciphertext, and a project can only be read with its
 * own tenant's key.
 *
 * <p>Composes over any {@link VersionCodec}, so the wire format underneath (Java serialization today, a
 * compact binary format tomorrow) is independent of the encryption layered on top.
 */
public final class EncryptingVersionCodec implements VersionCodec {

    private final VersionCodec base;
    private final TenantKeyring keyring;
    private final Function<String, String> tenantOfProject;

    public EncryptingVersionCodec(VersionCodec base, TenantKeyring keyring,
                                  Function<String, String> tenantOfProject) {
        this.base = base;
        this.keyring = keyring;
        this.tenantOfProject = tenantOfProject;
    }

    /** Seals with a {@link JavaSerializationVersionCodec} underneath. */
    public EncryptingVersionCodec(TenantKeyring keyring, Function<String, String> tenantOfProject) {
        this(new JavaSerializationVersionCodec(), keyring, tenantOfProject);
    }

    @Override
    public byte[] encode(String projectId, Version version) {
        return cipher(projectId).seal(base.encode(projectId, version));
    }

    @Override
    public Version decode(String projectId, byte[] data) {
        return base.decode(projectId, cipher(projectId).open(data));
    }

    private com.humanfactor.emf.repository.crypto.PayloadCipher cipher(String projectId) {
        return keyring.cipherFor(tenantOfProject.apply(projectId));
    }
}
