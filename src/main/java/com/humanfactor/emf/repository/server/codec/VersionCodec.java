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
}
