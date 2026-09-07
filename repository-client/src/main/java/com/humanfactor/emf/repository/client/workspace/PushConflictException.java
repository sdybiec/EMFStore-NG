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

    /**
     * Pinned to the value the JVM had been computing, so declaring an identity here changes nothing that already
     * exists on a wire or in a file.
     *
     * <p>Serializable only by inheritance — every {@link RuntimeException} is — and nothing writes this class to
     * storage, so unlike the operation taxonomy it carries the fragility without the exposure. It is pinned anyway
     * for one reason: an undeclared identity is a hash over the class's own member signatures, which makes "adding
     * a method to an exception" a thing whose safety depends on knowing every place instances of it might have
     * been serialized. Pinning removes the question rather than answering it each time.
     *
     * <p>Recovered rather than chosen, on the same principle as the durable classes: an invented value would be a
     * bet that nothing anywhere has ever serialized this, and the recovered one needs no such bet.
     */
    private static final long serialVersionUID = 7606022727791175720L;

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
