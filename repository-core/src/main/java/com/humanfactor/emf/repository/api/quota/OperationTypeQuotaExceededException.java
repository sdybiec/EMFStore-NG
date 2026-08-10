package com.humanfactor.emf.repository.api.quota;

/**
 * Thrown when a commit would push an <em>operation type</em> past its {@link CommitQuota} budget
 * (spec §4.2, §13.2, §14.7) — a cap on how many operations of one kind from the operation taxonomy
 * (attribute edits, reference changes, create/delete, …) may accumulate. A single commit charges
 * each type it carries by that type's count, so this bounds a specific kind of change independently
 * of the total volume. Mapped to HTTP {@code 402} over the transport (with an
 * {@code X-Quota-Scope: operation-type} marker) and reconstructed client-side.
 */
public final class OperationTypeQuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public OperationTypeQuotaExceededException(String message) {
        super(message);
    }
}
