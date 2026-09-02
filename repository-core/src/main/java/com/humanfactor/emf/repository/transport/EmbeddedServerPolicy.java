package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.protocol.RateLimiter;

/**
 * Edge policy an {@link EmbeddedServerProvider} must apply — the controls that belong at a transport rather than
 * below it, handed to the binding so it cannot simply not have them.
 *
 * <p>Most of what guards a call belongs in the service, where every transport inherits it and none can opt out;
 * the node drain gate moved there for exactly that reason. What is left here is what genuinely needs the request:
 * rate limiting keys on the caller's address when there is no session yet, and its whole purpose is to refuse
 * before the work is done, which the service layer is too late to do.
 *
 * <p>That distinction is worth stating because the alternative — each binding growing its own edge controls —
 * is how the Hessian port came to be unmetered while the JSON ports were not. Passing the policy through the SPI
 * makes it something a new binding receives and must decide what to do with, rather than something it silently
 * lacks.
 */
public record EmbeddedServerPolicy(RateLimiter rateLimiter) {

    /** No edge policy: unmetered. For an embedding where the socket is not a trust or load boundary. */
    public static EmbeddedServerPolicy none() {
        return new EmbeddedServerPolicy(null);
    }

    /**
     * Whether {@code key} may make a request now. Always true when no limiter is configured, so a binding can
     * call this unconditionally.
     */
    public boolean admits(String key) {
        return rateLimiter == null || rateLimiter.tryAcquire(key);
    }

    /** Seconds a refused caller should wait, for a {@code Retry-After} header; at least 1. */
    public long retryAfterSeconds() {
        return rateLimiter == null ? 1 : Math.max(1, rateLimiter.windowMillis() / 1000);
    }
}
