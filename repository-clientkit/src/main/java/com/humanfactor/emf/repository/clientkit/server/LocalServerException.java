package com.humanfactor.emf.repository.clientkit.server;

/** Raised when the Local Vellum server cannot be launched (drill-down {@code vellum-rcp-local-server-and-acl.md}). */
public class LocalServerException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public LocalServerException(String message, Throwable cause) {
        super(message, cause);
    }

    public LocalServerException(String message) {
        super(message);
    }
}
