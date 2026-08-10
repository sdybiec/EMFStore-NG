package com.humanfactor.emf.repository.security;

/** Thrown when a session is not authorized for an action on a project (spec §10). */
public final class AccessDeniedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AccessDeniedException(String username, String projectId, Action action) {
        super("access denied: " + username + " may not " + action + " on " + projectId);
    }

    public AccessDeniedException(String message) {
        super(message);
    }
}
