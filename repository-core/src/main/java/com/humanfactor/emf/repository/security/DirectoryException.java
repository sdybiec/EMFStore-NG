package com.humanfactor.emf.repository.security;

/**
 * Thrown when the directory cannot be reached or returns an infrastructure error during a
 * bind (spec §10). Distinct from {@link AuthenticationException}: a rejected credential is
 * <em>not</em> a {@code DirectoryException}, so a directory outage never reads as "bad
 * password" (and is not silently treated as a successful login).
 */
public final class DirectoryException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public DirectoryException(String message, Throwable cause) {
        super(message, cause);
    }
}
