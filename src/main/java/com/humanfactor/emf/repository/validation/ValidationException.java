package com.humanfactor.emf.repository.validation;

/** Thrown when a client change package fails trust-boundary validation (spec §14.1). */
public final class ValidationException extends RuntimeException {

    public ValidationException(String message) {
        super(message);
    }
}
