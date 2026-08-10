package com.humanfactor.emf.repository.clientkit.acl;

/**
 * Raised when a permission change would leave a project with no ADMIN (drill-down
 * {@code vellum-rcp-local-server-and-acl.md}, Part B). The workbench blocks the action before it reaches the
 * server, which enforces the same invariant.
 */
public class LastAdminException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public LastAdminException(String message) {
        super(message);
    }
}
