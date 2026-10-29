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
     * <p>Delegated rather than inherited, for the reason {@link #metadataOf} gives: the interface's default
     * would call <em>this</em> class's {@link #decode}, which is the lazy read, so a caller asking for a
     * materialised project would silently get a blob-backed one and the store's two reasons for asking —
     * a pending migration and the eager opt-out — would both be defeated through an encrypting codec only.
     *
     * <p><b>What the lazy read retains here is plaintext</b>, and that is not a new exposure: the graph it
     * replaces was the same data in a larger form, decrypted in the same heap. It is smaller and it is still
     * plaintext, so {@code invalidateProject}'s role in a crypto-shred (PROD-10) is unchanged and
     * {@code CachingPersistenceProvider}'s per-project opt-out remains the way to keep a tenant's bytes out of
     * memory altogether.
     */
    /**
     * {@inheritDoc}
     *
     * <p><b>Delegated, and until this existed partition-scoped reads were off on every encrypted node.</b> The
     * store used to ask {@code codec instanceof BinaryVersionCodec} instead of asking the codec, so a
     * deployment with {@code vellum.encryption-at-rest} got a silent, total fallback to whole-project reads —
     * for every project, at every snapshot interval, while the write path stamped partitionings through this
     * class's own {@code sizeOf} and {@code encodeTo} the whole time.
     *
     * <p>What it hands back holds <b>plaintext</b> spans over the decrypted blob, which is not a new exposure
     * for the reason {@link #decodeMaterialised} gives at length: {@link #decode} is itself the lazy read, so
     * every ordinary resolve on this codec has always decrypted into the same heap and retained more of it. A
     * tenant who must keep bytes out of memory altogether still does that with
     * {@code CachingPersistenceProvider}'s per-project opt-out, and {@code invalidateProject}'s role in a
     * PROD-10 shred is unchanged.
     */
    @Override
    public java.util.Optional<com.humanfactor.emf.repository.version.Snapshot> lazySnapshot(
            String projectId, byte[] data) {
        try (com.humanfactor.emf.repository.tracing.Span span = tracer.start("cipher.open")) {
            span.attribute("project", projectId);
            return base.lazySnapshot(projectId, cipher(projectId).open(data));
        }
    }

    @Override
    public Version decodeMaterialised(String projectId, byte[] data) {
        try (com.humanfactor.emf.repository.tracing.Span span = tracer.start("cipher.open")) {
            span.attribute("project", projectId);
            return base.decodeMaterialised(projectId, cipher(projectId).open(data));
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
     * {@inheritDoc}
     *
     * <p><b>Deliberately not delegated</b>, which is the opposite of {@link #metadataOf} above and for the
     * reason that one gives. A prefix read works because the first few kilobytes of a blob answer the question;
     * the first few kilobytes of <em>this</em> blob are ciphertext, and nothing can be read out of them without
     * opening the whole payload — which is the array path, and is what returning empty selects. Delegating would
     * hand {@code base} ciphertext and get a {@link com.humanfactor.emf.repository.server.persistence.PersistenceException}
     * or, worse, a plausible-looking misparse.
     *
     * <p>Overridden rather than inherited so that the refusal is written down where someone looking for it would
     * look, the way {@link #shouldReencode} is. An encrypted store keeps the behaviour {@code metadataOf} gives
     * it: the snapshot is not returned, but it is decrypted and walked.
     */
    @Override
    public java.util.Optional<com.humanfactor.emf.repository.change.ChangePackage> changePackageOf(
            String projectId, java.io.InputStream data) {
        return java.util.Optional.empty();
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
