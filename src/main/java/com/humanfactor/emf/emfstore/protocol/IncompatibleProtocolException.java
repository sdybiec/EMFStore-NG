package com.humanfactor.emf.emfstore.protocol;

/** Thrown when a client's protocol version is outside the server's supported range (spec §14.3). */
public final class IncompatibleProtocolException extends RuntimeException {

    public IncompatibleProtocolException(String message) {
        super(message);
    }
}
