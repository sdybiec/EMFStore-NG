package com.humanfactor.emf.repository.api.admin;

/**
 * Thrown when an {@link AdminControlApi} command targets a subsystem the deployment did not wire (e.g. a
 * {@code cancelJob} with no {@code JobStore} configured). An {@link IllegalStateException} so existing callers
 * still catch it, but distinct so the admin HTTP transport can map it to {@code 501 Not Implemented} rather
 * than a generic conflict.
 */
public final class AdminNotConfiguredException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public AdminNotConfiguredException(String subsystem) {
        super("admin control not configured with " + subsystem);
    }
}
