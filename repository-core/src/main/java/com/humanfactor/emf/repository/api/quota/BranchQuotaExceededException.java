package com.humanfactor.emf.repository.api.quota;

/**
 * Thrown when a commit would push a single <em>branch</em> past its {@link CommitQuota} budget
 * (spec §13.2, §14.7) — a cap on the total commits and/or operations one branch of a project may
 * accumulate. The finest quota scope: a branch is keyed by its (project, branch) pair, so branches
 * of the same project — and same-named branches in different projects — are budgeted independently.
 * Distinct from the identity, tenant, and project scopes. Mapped to HTTP {@code 402} over the
 * transport (with an {@code X-Quota-Scope: branch} marker) and reconstructed client-side.
 */
public final class BranchQuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public BranchQuotaExceededException(String message) {
        super(message);
    }
}
