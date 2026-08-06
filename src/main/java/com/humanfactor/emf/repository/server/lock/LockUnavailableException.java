package com.humanfactor.emf.repository.server.lock;

/** Thrown when a {@code sync} lock is held by another client (spec §7.3). */
public final class LockUnavailableException extends RuntimeException {

    public LockUnavailableException(String projectId, String holder) {
        super("project " + projectId + " is locked by " + holder);
    }

    /** Reconstructs the exception from a transport error message (spec §3.2). */
    public LockUnavailableException(String message) {
        super(message);
    }
}
