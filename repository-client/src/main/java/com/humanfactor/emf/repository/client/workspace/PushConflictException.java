package com.humanfactor.emf.repository.client.workspace;

/**
 * Thrown by {@link WorkspaceProject#push(String, com.humanfactor.emf.repository.merge.HeadlessMergePolicy)} when the
 * rebase step hits a hard conflict the merge policy declined to resolve (e.g. the safe
 * {@link com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy} default aborting on a real collision).
 *
 * <p>The commit-with-rebase loop cannot make progress without a resolution decision, so the fast path stops here rather
 * than looping. The unresolved {@link #inbox()} is carried so the caller can present the collision and choose a policy —
 * folding "commit, and tell me if it conflicted" into one throw for the 80% case while keeping the decision explicit.
 */
public final class PushConflictException extends RuntimeException {

    private final transient ConflictInbox inbox;

    PushConflictException(String projectName, ConflictInbox inbox) {
        super("push of '" + projectName + "' hit a hard conflict the merge policy did not resolve");
        this.inbox = inbox;
    }

    /** The unified conflict inbox at the point the push aborted — the collisions the caller must resolve. */
    public ConflictInbox inbox() {
        return inbox;
    }
}
