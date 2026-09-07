package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.validate.Violation;

import java.util.List;

/**
 * Thrown by the {@code orThrow()} convenience overloads on the {@link SyncResults} outcome records (golden-paths
 * design note §Option 4): the throwing fast path, so the common "it worked" case reads linearly and only the caller
 * that wants to branch on {@link SyncResults.CommitResult.Status a status} keeps the typed result. Folds every
 * unhappy outcome — a stale-base rejection, a hard conflict, a pre-commit validation failure — into one throw whose
 * {@link #violations()} carries the validation detail when there is any.
 */
public final class SyncOutcomeException extends RuntimeException {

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
    private static final long serialVersionUID = -4790254341021141841L;

    private final transient List<Violation> violations;

    public SyncOutcomeException(String message) {
        this(message, List.of());
    }

    public SyncOutcomeException(String message, List<Violation> violations) {
        super(message);
        this.violations = violations == null ? List.of() : List.copyOf(violations);
    }

    /** The pre-commit validation failures, when this outcome was an {@code INVALID} commit; empty otherwise. */
    public List<Violation> violations() {
        return violations;
    }
}
