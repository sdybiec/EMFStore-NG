package com.humanfactor.emf.repository.api;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * Thrown when an optimistic commit cannot proceed (spec §7.1): the branch head moved
 * since the client's base version, or the project is held by another client's
 * {@code sync} lock (spec §7.3). The client must {@code update} and retry.
 */
public final class CommitRejectedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public CommitRejectedException(String message) {
        super(message);
    }

    public static CommitRejectedException staleBase(String projectId, String branch,
                                                    VersionId expected, VersionId actualHead) {
        return new CommitRejectedException("commit rejected on " + projectId + "/" + branch
                + ": base " + expected + " is stale (head is now " + actualHead + ")");
    }

    public static CommitRejectedException locked(String projectId) {
        return new CommitRejectedException("commit rejected: " + projectId
                + " is locked by another client's sync");
    }
}
