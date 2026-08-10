package com.humanfactor.emf.repository.transport.http;

/**
 * The caller exceeded the edge request-rate limit (spec §14.7). Surfaced over HTTP as
 * {@code 429 Too Many Requests} (with a {@code Retry-After} hint) and reconstructed on the
 * client so a throttled call fails with the same type on both sides.
 */
public final class RateLimitedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public RateLimitedException(String message) {
        super(message);
    }
}
