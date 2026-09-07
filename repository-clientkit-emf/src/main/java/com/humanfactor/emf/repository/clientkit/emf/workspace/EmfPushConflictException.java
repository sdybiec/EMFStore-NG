package com.humanfactor.emf.repository.clientkit.emf.workspace;

/**
 * Thrown by {@link EmfWorkspaceProject#push(String, com.humanfactor.emf.repository.merge.HeadlessMergePolicy)} when
 * the rebase step hits a hard conflict the merge policy declined to resolve (e.g. the safe
 * {@link com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy} default aborting on a real collision).
 * The commit-with-rebase loop cannot make progress without a resolution decision, so the fast path stops here; the
 * caller resolves explicitly through {@link EmfWorkspaceProject#resolve} under a chosen policy.
 */
public final class EmfPushConflictException extends RuntimeException {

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
    private static final long serialVersionUID = -7050134493616701856L;

    EmfPushConflictException(String projectId) {
        super("push of '" + projectId + "' hit a hard conflict the merge policy did not resolve");
    }
}
