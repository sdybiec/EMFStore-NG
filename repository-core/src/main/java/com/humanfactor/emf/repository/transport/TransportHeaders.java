package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.logging.CorrelationContext;
import com.humanfactor.emf.repository.tracing.TraceContext;

import java.util.function.BiConsumer;

/**
 * Request headers that are part of the wire contract rather than one transport's private business — held in
 * core so every binding names them identically.
 *
 * <p>{@link #SESSION} is the one that matters. Authentication is per-transport plumbing but the credential is
 * not: a session minted by {@code login} on the JSON port is the same session the Hessian port accepts, and a
 * client that authenticates against one node authenticates against every port that node opens. Two bindings
 * spelling the header differently would not fail loudly — the second port would simply see no credential on
 * every request and refuse every caller, or (worse, before this was enforced) ignore the question entirely.
 */
public final class TransportHeaders {

    private TransportHeaders() {
    }

    /** Carries the caller's {@code SessionId} on every authenticated call, on every port. */
    public static final String SESSION = "X-Session-Id";

    /**
     * Stamps the request-context headers onto an outbound call — the correlation id (PROD-03) and the W3C
     * traceparent (PROD-07) — so the server binds its own context from the caller's rather than starting fresh.
     *
     * <p>Both are read from the calling thread at <em>send</em> time, which is why this is a method and not a
     * map: unlike the session, they change per call, and a client that captured them once would stamp every
     * later request with the first request's trace.
     *
     * <p>{@code currentOrNew} rather than "the current one, if any": a call outside any scope still carries an
     * id, so the server always has one to log against. A request with no correlation id is the one whose journey
     * through the fleet cannot be reconstructed afterwards, which is precisely when someone needs it.
     */
    public static void stampContext(BiConsumer<String, String> header) {
        header.accept(CorrelationContext.HEADER, CorrelationContext.currentOrNew());
        header.accept(TraceContext.HEADER, TraceContext.currentTraceparent());
    }
}
