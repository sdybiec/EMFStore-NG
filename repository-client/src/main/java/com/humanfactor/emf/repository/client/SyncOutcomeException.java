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
