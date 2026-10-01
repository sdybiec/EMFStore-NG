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
     * The branch {@code data}'s version was committed on, without building the {@link Version}.
     *
     * <p>For callers that need one field of a version's identity and nothing else. The default decodes the
     * whole blob, which is correct and is what every caller used to do; a codec whose format puts the branch
     * in its header should override it, because the whole blob can be a complete copy of the project.
     *
     * <p><b>This is not a micro-optimisation.</b> {@code VersioningEngine.prepareSnapshot} asks for the base
     * version solely to compare its branch against the one being committed to, and a version that carries a
     * snapshot carries the entire project state. So the cost of every commit was proportional to the size of
     * the whole repository, and a first import of a 44,400-file music library died of
     * {@code OutOfMemoryError} inside {@code readProject} on its ninth commit — decoding megabytes to read a
     * string that sits in the first few bytes.
     */
    default String branchOf(String projectId, byte[] data) {
        return decode(projectId, data).branch();
    }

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
