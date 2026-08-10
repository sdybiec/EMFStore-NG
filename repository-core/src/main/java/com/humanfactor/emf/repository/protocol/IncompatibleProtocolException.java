package com.humanfactor.emf.repository.protocol;

/** Thrown when a client's protocol version is outside the server's supported range (spec §14.3). */
public final class IncompatibleProtocolException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public IncompatibleProtocolException(String message) {
        super(message);
    }
}
