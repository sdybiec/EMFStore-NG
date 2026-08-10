package com.humanfactor.emf.repository.transport.http;

/**
 * A request body exceeded the server's size limit (spec §14.7): a blob upload past
 * {@code maxBlobBytes}. Surfaced over HTTP as {@code 413 Payload Too Large} and reconstructed
 * on the client so an over-sized upload fails with the same type on both sides.
 */
public final class PayloadTooLargeException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public PayloadTooLargeException(String message) {
        super(message);
    }
}
