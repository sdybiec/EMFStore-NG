package com.humanfactor.emf.repository.admin.retention;

import com.humanfactor.emf.repository.version.Version;

/**
 * Cold-storage destination for pruned versions (production-readiness PROD-09). The retention executor
 * <b>archives then deletes</b>: every version it removes from the live store is first handed here, so a prune
 * is never a pure loss — the history can be produced for audit, legal hold, or a cold restore. A deployer
 * supplies a durable sink (object storage, a WORM bucket); {@link InMemoryArchiveSink} is the reference.
 */
@FunctionalInterface
public interface ArchiveSink {

    /** Durably stores {@code version} of {@code projectId} before it is deleted from the live store. */
    void archive(String projectId, Version version);

    /** A sink that discards — for when retention should delete without cold-storage retention. */
    ArchiveSink DISCARD = (projectId, version) -> {
    };
}
