package com.humanfactor.emf.repository.security;

/**
 * Thrown when a new password fails the configured {@link PasswordPolicy} (ADR&nbsp;0003 Phase&nbsp;3) — too short,
 * or on a deny list. Extends {@link IllegalArgumentException} so the admin transport maps it to a 400, distinct
 * from an authentication failure.
 */
public class WeakPasswordException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public WeakPasswordException(String message) {
        super(message);
    }
}
