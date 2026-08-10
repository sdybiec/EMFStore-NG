package com.humanfactor.emf.repository.governance;

/**
 * Thrown when a tenant's data is accessed from a region other than the one it is pinned to
 * (production-readiness PROD-16, data residency). Enforces that data bound to a region never leaves it.
 */
public final class ResidencyViolationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public ResidencyViolationException(String tenant, String required, String actual) {
        super("tenant '" + tenant + "' is pinned to region '" + required + "' but was accessed from '"
                + actual + "'");
    }
}
