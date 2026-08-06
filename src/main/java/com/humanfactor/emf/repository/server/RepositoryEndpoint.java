package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.server.lock.LockManager.LockToken;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * The server operations a synchronizing client needs (spec §7): the subset of the repository
 * service that {@link com.humanfactor.emf.repository.client.SynchronizationController} drives —
 * optimistic commit, head lookup, change fetch, and {@code sync} locking.
 *
 * <p>Extracting this as an interface makes the client sync protocol transport-agnostic: the
 * controller runs unchanged over the in-process {@link RepositoryService} or over a remote
 * binding (the JSON/HTTPS {@code RepositoryHttpClient}), which speaks the same contract to a
 * server across the network. Over an authenticated transport the {@code owner} argument to
 * {@link #commit} / {@link #acquireLock} is superseded by the caller's authenticated identity
 * (the lock is owned by the session principal), so a client-chosen owner string is advisory.
 */
public interface RepositoryEndpoint {

    /** Optimistic commit carrying the caller's lock-owner identity (spec §7.1, §14.8). */
    Version commit(String projectId, String branch, VersionId expectedBase,
                   ChangePackage changePackage, LogMessage log, String owner);

    /**
     * Optimistic commit with a client idempotency token (spec §14.3): a retry carrying the same token
     * returns the already-committed version instead of appending a duplicate. The default ignores the
     * token (endpoints without a {@code CommitTokenStore} simply commit); {@link RepositoryService}
     * overrides it to de-duplicate. A {@code null} token behaves like the plain commit.
     */
    default Version commit(String projectId, String branch, VersionId expectedBase,
                           ChangePackage changePackage, LogMessage log, String owner, CommitToken token) {
        return commit(projectId, branch, expectedBase, changePackage, log, owner);
    }

    /** The current head version of a branch (spec §7.2). */
    VersionId headOf(String projectId, String branch);

    /** The operations between two versions, oldest first (spec §7.2). */
    List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to);

    /** Acquires the project's {@code sync} lock for {@code owner} (spec §7.3). */
    LockToken acquireLock(String projectId, String owner);

    /** Releases a previously acquired {@code sync} lock (spec §7.3). */
    void releaseLock(String projectId, LockToken token);
}
