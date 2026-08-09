package com.humanfactor.emf.repository.tracing;

import com.humanfactor.emf.repository.logging.CorrelationContext;

/**
 * The current {@link SpanContext} on this thread and its propagation across the wire (production-readiness
 * PROD-07). Mirrors {@link CorrelationContext}: a thread-local source of truth plus a scope that restores the
 * prior context on close, so spans and correlation ids are established and torn down together at the request
 * edge.
 *
 * <p>Propagation uses the W3C {@value #HEADER} header. When a request arrives with no trace, a new one is
 * minted whose trace id is <b>derived from the correlation id</b> where possible, so a single request's logs
 * ({@code correlationId}) and trace ({@code traceId}) cross-reference.
 */
public final class TraceContext {

    private TraceContext() {
    }

    /** The W3C trace-context header carrying the trace/span id across the wire. */
    public static final String HEADER = "traceparent";

    private static final ThreadLocal<SpanContext> CURRENT = new ThreadLocal<>();

    /** A scope that restores the prior span context on {@link #close()} (nesting-safe). */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /** The current span context, or {@code null} if none is active. */
    public static SpanContext current() {
        return CURRENT.get();
    }

    /** Sets the current span context (used by a {@link Tracer} when it enters a child span). */
    public static void set(SpanContext context) {
        if (context == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(context);
        }
    }

    /**
     * Begins a trace scope from an inbound {@value #HEADER} value. If it is absent or malformed, a fresh root
     * trace is minted whose id derives from the current correlation id, tying the trace to the logs. The
     * returned {@link Scope} restores the prior context on close — use with try-with-resources at the edge.
     */
    public static Scope begin(String traceparent) {
        SpanContext prior = CURRENT.get();
        SpanContext incoming = SpanContext.fromTraceparent(traceparent);
        SpanContext established = incoming != null
                ? incoming
                : new SpanContext(SpanContext.traceIdFrom(CorrelationContext.correlationId()),
                        SpanContext.newSpanId(), true);
        CURRENT.set(established);
        return () -> set(prior);
    }

    /** The {@value #HEADER} value for the current context, or a fresh root's — for stamping an outbound call. */
    public static String currentTraceparent() {
        SpanContext current = CURRENT.get();
        return (current != null ? current : SpanContext.root()).toTraceparent();
    }
}
