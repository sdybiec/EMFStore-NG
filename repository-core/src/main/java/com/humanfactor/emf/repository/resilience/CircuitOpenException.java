package com.humanfactor.emf.repository.resilience;

/**
 * Thrown by a {@link CircuitBreaker} that is open and cooling down (production-readiness PROD-12): the guarded
 * dependency is failing, so the call is refused fast rather than piled onto a sick backend. Fail-closed — a
 * refused call never returns a fabricated result.
 */
public final class CircuitOpenException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public CircuitOpenException(String breakerName) {
        super("circuit '" + breakerName + "' is open; dependency unhealthy, failing fast");
    }
}
