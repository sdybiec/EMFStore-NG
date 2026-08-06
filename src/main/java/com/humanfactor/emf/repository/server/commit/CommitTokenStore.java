package com.humanfactor.emf.repository.server.commit;

import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.version.Version;

/**
 * Remembers which {@link CommitToken}s have already committed, so a retried commit returns the
 * original version instead of appending a duplicate (spec §14.3, exactly-once under network loss).
 *
 * <p>Extracting it as an SPI lets a fleet of nodes share the record: with a shared
 * {@link JdbcCommitTokenStore}, a retry that lands on a <em>different</em> node still finds the
 * token and returns the first result — exactly-once fleet-wide, not just per node. The default is
 * {@link InMemoryCommitTokenStore} (single node). Token operations run inside the commit critical
 * section (see {@link CommitCoordinator}), so they are already serialized per project.
 */
public interface CommitTokenStore {

    /** The version a prior commit with this token produced, or {@code null} if none. */
    Version find(String projectId, CommitToken token);

    /** Records that {@code token} committed {@code version} (first record wins). */
    void record(String projectId, CommitToken token, Version version);
}
