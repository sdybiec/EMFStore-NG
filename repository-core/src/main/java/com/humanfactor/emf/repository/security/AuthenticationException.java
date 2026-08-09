package com.humanfactor.emf.repository.security;

/** Thrown when credentials are invalid or a session is missing/expired (spec §10). */
public final class AuthenticationException extends RuntimeException {

    public AuthenticationException(String message) {
        super(message);
    }
}
