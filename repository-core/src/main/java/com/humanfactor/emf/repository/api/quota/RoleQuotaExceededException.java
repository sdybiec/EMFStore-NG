package com.humanfactor.emf.repository.api.quota;

/**
 * Thrown when a commit would push a <em>role</em> past its {@link CommitQuota} budget (spec §10,
 * §13.2, §14.7) — a cap on the total commits and/or operations attributable to writers acting in a
 * given role (e.g. capping a {@code contributor} role more tightly than a {@code maintainer} one).
 * Distinct from the identity, tenant, project, and branch scopes. Mapped to HTTP {@code 402} over
 * the transport (with an {@code X-Quota-Scope: role} marker) and reconstructed client-side.
 */
public final class RoleQuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public RoleQuotaExceededException(String message) {
        super(message);
    }
}
