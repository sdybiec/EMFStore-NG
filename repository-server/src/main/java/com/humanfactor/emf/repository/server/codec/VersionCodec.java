package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Version;

/**
 * Turns a {@link Version} into the bytes a byte-backed {@link PersistenceProvider} stores, and back
 * (spec §12, §14.5). The default is {@link JavaSerializationVersionCodec} (plaintext Java
 * serialization); {@link EncryptingVersionCodec} decorates any codec to seal those bytes per tenant,
 * so encryption at rest slots in at the storage boundary without the versioning engine knowing.
 *
 * <p>The {@code projectId} is passed to both directions so a codec can key its behaviour on the
 * project (and thus the tenant) whose bytes it is handling.
 */
public interface VersionCodec {

    /** Encodes {@code version} of {@code projectId} into storage bytes. */
    byte[] encode(String projectId, Version version);

    /** Decodes bytes produced by {@link #encode(String, Version)} back into a {@link Version}. */
    Version decode(String projectId, byte[] data);

    /**
     * Read-repair predicate: whether {@code data} — bytes this codec produced, possibly by an older generation
     * of it — is in a superseded on-disk form that {@link #encode} would now write differently, so a byte-backed
     * {@link PersistenceProvider} can upgrade the row in place as it reads it. The default is {@code false}: a
     * codec with one stable format has nothing to migrate. Detection runs on every read, so an override must be
     * cheap (a header sniff); a codec that cannot decide without expensive work — e.g. decrypting to see the
     * format sealed inside — should stay {@code false} and rely on the batch re-encode pass instead.
     */
    default boolean shouldReencode(String projectId, byte[] data) {
        return false;
    }
}
