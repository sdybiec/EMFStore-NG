package com.humanfactor.emf.repository.server.persistence;

/** Wraps a lower-level persistence failure (e.g. SQL or I/O) from a provider (spec §12). */
public final class PersistenceException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public PersistenceException(String message) {
        super(message);
    }

    public PersistenceException(String message, Throwable cause) {
        super(message, cause);
    }
}
