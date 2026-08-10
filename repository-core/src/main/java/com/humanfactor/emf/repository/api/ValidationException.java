package com.humanfactor.emf.repository.api;

/** Thrown when a client change package fails trust-boundary validation (spec §14.1). */
public final class ValidationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public ValidationException(String message) {
        super(message);
    }
}
