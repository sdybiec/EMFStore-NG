package com.humanfactor.emf.repository.security;

/** Thrown when credentials are invalid or a session is missing/expired (spec §10). */
public final class AuthenticationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AuthenticationException(String message) {
        super(message);
    }
}
