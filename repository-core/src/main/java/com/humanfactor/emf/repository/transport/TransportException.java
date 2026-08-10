package com.humanfactor.emf.repository.transport;

/**
 * A transport-level failure (spec §3.2): the request could not be completed because of an
 * I/O, TLS, or protocol error — distinct from a server-side domain error (which is mapped
 * back to its original exception type such as {@code AuthenticationException} or
 * {@code CommitRejectedException} so remote calls surface the same failures as in-process
 * calls).
 */
public final class TransportException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public TransportException(String message) {
        super(message);
    }

    public TransportException(String message, Throwable cause) {
        super(message, cause);
    }
}
