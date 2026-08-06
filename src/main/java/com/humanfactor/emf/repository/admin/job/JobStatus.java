package com.humanfactor.emf.repository.admin.job;

/**
 * Lifecycle state of an admin campaign job (production-readiness PROD-11).
 *
 * <pre>
 *   PENDING ──▶ RUNNING ──▶ COMPLETED
 *                  │  └────▶ FAILED     (exhausted retries; resumable)
 *                  └───────▶ CANCELLED  (operator requested)
 * </pre>
 * {@link #RUNNING} is the only non-terminal, claimable state alongside {@link #PENDING}; the three terminals
 * release the fleet lease.
 */
public enum JobStatus {
    PENDING, RUNNING, COMPLETED, FAILED, CANCELLED;

    public boolean terminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
}
