package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.Optional;

/**
 * A provider that can hand back a version whose snapshot reads from the stored bytes instead of being decoded
 * into a graph — the capability {@code VersioningEngine.resolve} probes for (ADR 0017 phase 6).
 *
 * <h2>Optional, like the encode's</h2>
 *
 * Not every provider can do this and not every blob can be read this way. An in-memory provider holds decoded
 * {@link Version}s and has no bytes to be lazy about; an encrypting codec wraps the binary one, so the bytes a
 * row holds are not the format the index understands. Both answer {@link Optional#empty()} and the engine resolves
 * exactly as it did before, which is why this is a probe and not a method on {@code PersistenceProvider}.
 *
 * <p>The failure mode being avoided is worth naming: a provider that returned a lazy version it could not
 * actually serve — an index over bytes that are not the binary format — would hand back a project that answers
 * "absent" for every element. So the contract is to return empty rather than to guess, and the one implementation
 * checks its codec rather than its configuration.
 */
public interface LazySnapshotReads {

    /**
     * The version, with its snapshot's state read from the blob rather than materialised; empty when this
     * provider cannot.
     *
     * <p>The change package <b>is</b> decoded — a resolve replays it — so the saving is exactly the snapshot's
     * project, which is the row this ADR's budget is about.
     */
    Optional<Version> versionWithLazySnapshot(String projectId, VersionId id);
}
