package com.humanfactor.emf.repository.security;

/**
 * Raised when a permission change would leave a project with no ADMIN (spec §13.2). A project must always keep
 * at least one ADMIN, so the sole admin can be neither revoked nor demoted. Extends {@link IllegalStateException}
 * so the HTTP transport maps it to 409 Conflict.
 */
public class LastAdminException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public LastAdminException(String message) {
        super(message);
    }
}
