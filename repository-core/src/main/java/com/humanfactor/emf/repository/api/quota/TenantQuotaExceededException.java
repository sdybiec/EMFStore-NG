package com.humanfactor.emf.repository.api.quota;

/**
 * Thrown when a commit would push a <em>tenant</em> past its aggregate {@link CommitQuota} budget
 * (spec §13.2, §14.7) — the shared cap across all identities in the tenant, exhausted regardless of
 * which member is writing. Distinct from {@link IdentityQuotaExceededException} (the per-identity
 * cap): a commit can fit the caller's own budget yet still overrun the tenant's. Mapped to HTTP
 * {@code 402} over the transport (with an {@code X-Quota-Scope: tenant} marker) and reconstructed
 * client-side.
 */
public final class TenantQuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public TenantQuotaExceededException(String message) {
        super(message);
    }
}
