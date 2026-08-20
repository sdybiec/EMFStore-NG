package com.humanfactor.emf.repository.clientkit.emf.workspace;

/**
 * Thrown by {@link EmfWorkspaceProject#push(String, com.humanfactor.emf.repository.merge.HeadlessMergePolicy)} when
 * the rebase step hits a hard conflict the merge policy declined to resolve (e.g. the safe
 * {@link com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy} default aborting on a real collision).
 * The commit-with-rebase loop cannot make progress without a resolution decision, so the fast path stops here; the
 * caller resolves explicitly through {@link EmfWorkspaceProject#resolve} under a chosen policy.
 */
public final class EmfPushConflictException extends RuntimeException {

    EmfPushConflictException(String projectId) {
        super("push of '" + projectId + "' hit a hard conflict the merge policy did not resolve");
    }
}
