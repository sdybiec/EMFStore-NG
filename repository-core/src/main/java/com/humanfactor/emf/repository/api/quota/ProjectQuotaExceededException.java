package com.humanfactor.emf.repository.api.quota;

/**
 * Thrown when a commit would push a <em>project</em> past its {@link CommitQuota} budget
 * (spec §13.2, §14.7) — a cap on the total commits and/or operations a single project may
 * accumulate, regardless of who writes them. Distinct from {@link IdentityQuotaExceededException}
 * (per writer) and {@link TenantQuotaExceededException} (per organization): this bounds the size of
 * one project's history. Mapped to HTTP {@code 402} over the transport (with an
 * {@code X-Quota-Scope: project} marker) and reconstructed client-side.
 */
public final class ProjectQuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public ProjectQuotaExceededException(String message) {
        super(message);
    }
}
