package com.humanfactor.emf.repository.tracing;

import com.humanfactor.emf.repository.logging.CorrelationContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for {@link SpanContext} + {@link TraceContext} (production-readiness PROD-07): W3C
 * {@code traceparent} round-tripping, malformed-header tolerance, scope nesting, and the correlation-id ↔
 * trace-id tie-in.
 */
class TraceContextTest {

    @AfterEach
    void clear() {
        TraceContext.set(null);
    }

    @Test
    void traceparentRoundTrips() {
        SpanContext ctx = new SpanContext("0af7651916cd43dd8448eb211c80319c", "b7ad6b7169203331", true);
        assertEquals("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", ctx.toTraceparent());
        assertEquals(ctx, SpanContext.fromTraceparent(ctx.toTraceparent()));
    }

    @Test
    void aChildKeepsTheTraceButGetsaNewSpanId() {
        SpanContext parent = SpanContext.root();
        SpanContext child = parent.child();
        assertEquals(parent.traceId(), child.traceId());
        assertTrue(!parent.spanId().equals(child.spanId()));
        assertEquals(parent.sampled(), child.sampled());
    }

    @Test
    void malformedTraceparentIsIgnoredNotThrown() {
        assertNull(SpanContext.fromTraceparent(null));
        assertNull(SpanContext.fromTraceparent("garbage"));
        assertNull(SpanContext.fromTraceparent("00-tooshort-b7ad6b7169203331-01"));
        assertNull(SpanContext.fromTraceparent("00-XYZ7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"));
    }

    @Test
    void beginHonorsAnInboundTrace() {
        SpanContext inbound = SpanContext.root();
        try (TraceContext.Scope s = TraceContext.begin(inbound.toTraceparent())) {
            assertEquals(inbound.traceId(), TraceContext.current().traceId());
        }
        assertNull(TraceContext.current());
    }

    @Test
    void beginWithoutInboundMintsaTraceFromTheCorrelationId() {
        // A 32-hex-derivable correlation id becomes the trace id, tying logs and traces together.
        try (CorrelationContext.Scope cc = CorrelationContext.begin("0af7651916cd43dd8448eb211c80319c")) {
            try (TraceContext.Scope ts = TraceContext.begin(null)) {
                assertEquals("0af7651916cd43dd8448eb211c80319c", TraceContext.current().traceId());
            }
        }
    }

    @Test
    void nestedScopesRestoreTheParentTrace() {
        SpanContext outer = SpanContext.root();
        try (TraceContext.Scope o = TraceContext.begin(outer.toTraceparent())) {
            assertEquals(outer.spanId(), TraceContext.current().spanId());
            SpanContext inner = SpanContext.root();
            try (TraceContext.Scope i = TraceContext.begin(inner.toTraceparent())) {
                assertEquals(inner.spanId(), TraceContext.current().spanId());
            }
            assertEquals(outer.spanId(), TraceContext.current().spanId());
        }
        assertNull(TraceContext.current());
    }

    @Test
    void currentTraceparentMintsWhenNoTraceIsActive() {
        assertNull(TraceContext.current());
        String tp = TraceContext.currentTraceparent();
        assertNotNull(SpanContext.fromTraceparent(tp)); // a valid, parseable root
        assertNull(TraceContext.current()); // ...and stamping it did not open a lingering scope
    }
}
