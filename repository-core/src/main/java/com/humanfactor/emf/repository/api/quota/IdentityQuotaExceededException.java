package com.humanfactor.emf.repository.api.quota;

/**
 * Thrown when a commit would push an authenticated identity past its {@link IdentityQuota} budget
 * (spec §13.2, §14.7). Distinct from a {@code RateLimitedException} (short-term request-rate flow
 * control): this is a cumulative resource cap — total commits and/or operations an identity may
 * contribute. Mapped to HTTP {@code 402} over the transport and reconstructed client-side.
 */
public final class IdentityQuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public IdentityQuotaExceededException(String message) {
        super(message);
    }
}
