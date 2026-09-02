package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.TransportHeaders;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The bucket a request is metered against: its session when it carries one, else the client address.
 *
 * <p>Keyed identically to {@code RepositoryHttpServer.rateLimitKey}, and that is load-bearing rather than tidy.
 * The launcher hands both ports the <em>same</em> {@code RateLimiter} instance, so a caller who spreads traffic
 * across the JSON and Hessian ports spends one budget instead of two — which is what a per-caller limit is
 * supposed to mean. Different key formats would silently give the same client two.
 */
final class RateLimitKey {

    private RateLimitKey() {
    }

    static String of(HttpServletRequest request) {
        String session = request.getHeader(TransportHeaders.SESSION);
        if (session != null && !session.isEmpty()) {
            return "session:" + session;
        }
        String remote = request.getRemoteAddr();
        return "ip:" + (remote == null ? "unknown" : remote);
    }
}
