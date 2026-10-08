package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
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
    private com.humanfactor.emf.repository.tracing.Tracer tracer =
            com.humanfactor.emf.repository.tracing.Tracer.NOOP;

    public EncryptingVersionCodec(VersionCodec base, TenantKeyring keyring,
                                  Function<String, String> tenantOfProject) {
        this.base = base;
        this.keyring = keyring;
        this.tenantOfProject = tenantOfProject;
    }

    /**
     * Attaches a {@link com.humanfactor.emf.repository.tracing.Tracer} (production-readiness PROD-07) so the
     * seal/open cipher work shows as {@code cipher.seal}/{@code cipher.open} spans nested under the commit or
     * checkout that drove it — making cipher latency visible in a trace. Default {@code Tracer.NOOP}.
     */
    public EncryptingVersionCodec withTracer(com.humanfactor.emf.repository.tracing.Tracer tracer) {
        this.tracer = tracer;
        return this;
    }

    /** Seals with the explicit {@link BinaryVersionCodec} underneath (PROD-01). */
    public EncryptingVersionCodec(TenantKeyring keyring, Function<String, String> tenantOfProject) {
        this(new BinaryVersionCodec(), keyring, tenantOfProject);
    }

    @Override
    public byte[] encode(String projectId, Version version) {
        byte[] plaintext = base.encode(projectId, version);
        try (com.humanfactor.emf.repository.tracing.Span span = tracer.start("cipher.seal")) {
            span.attribute("project", projectId);
            return cipher(projectId).seal(plaintext);
        }
    }

    @Override
    public Version decode(String projectId, byte[] data) {
        try (com.humanfactor.emf.repository.tracing.Span span = tracer.start("cipher.open")) {
            span.attribute("project", projectId);
            return base.decode(projectId, cipher(projectId).open(data));
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Delegated rather than inherited. The default would call {@link #decode}, which is the full read this
     * exists to avoid — so an encrypted repository would have silently kept the behaviour that exhausted a heap,
     * and nothing would have said so.
     */
    @Override
    public Version metadataOf(String projectId, byte[] data) {
        try (com.humanfactor.emf.repository.tracing.Span span = tracer.start("cipher.open")) {
            span.attribute("project", projectId);
            return base.metadataOf(projectId, cipher(projectId).open(data));
        }
    }

    /**
     * Never re-encodes on read: the stored bytes are ciphertext, so the format sealed inside cannot be sniffed
     * without decrypting every blob on every read, and re-sealing is non-deterministic. An encrypted store
     * migrates format (and re-keys) through the batch {@code reencode} pass instead.
     */
    @Override
    public boolean shouldReencode(String projectId, byte[] data) {
        return false;
    }

    private com.humanfactor.emf.repository.crypto.PayloadCipher cipher(String projectId) {
        return keyring.cipherFor(tenantOfProject.apply(projectId));
    }
}
