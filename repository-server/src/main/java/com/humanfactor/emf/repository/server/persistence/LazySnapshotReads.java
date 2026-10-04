package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.version.Snapshot;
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
     * The version's snapshot, its state read from the blob rather than materialised; empty when this provider
     * cannot, or when the version carries no snapshot.
     *
     * <p><b>A snapshot rather than a version, since phase 9.</b> This handed back a whole {@code Version} and
     * the change package in front of the snapshot was decoded to do it — measured at 211 bytes of garbage per
     * operation, which on an import-shaped commit is about 9 MB a resolve for a package the resolve never
     * reads: it replays the versions <em>after</em> the snapshot, and fetches those itself. Narrowing the
     * return to what the one caller wants removes the cost and the trap at once, since there is no longer a
     * {@code Version} with a conspicuously absent change package to hand anybody.
     */
    Optional<Snapshot> lazySnapshotAt(String projectId, VersionId id);
}
