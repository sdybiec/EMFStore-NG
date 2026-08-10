package com.humanfactor.emf.repository.api.quota;

/**
 * Thrown when a commit would exceed a <em>time-window</em> commit quota (spec §13.2, §14.7) — a cap
 * on the total commits and/or operations accepted within each rolling window (e.g. "N operations
 * per hour"), refreshed when the window advances. Unlike the cumulative identity/tenant/project/
 * branch/role budgets, this is a throughput ceiling that resets each window; unlike the edge rate
 * limiter (request count), it weighs operations and is enforced in the commit path. Mapped to HTTP
 * {@code 402} over the transport (with an {@code X-Quota-Scope: window} marker) and reconstructed
 * client-side.
 */
public final class WindowedQuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public WindowedQuotaExceededException(String message) {
        super(message);
    }
}
