package com.humanfactor.emf.repository.tracing;

import java.util.UUID;

/**
 * The propagatable identity of a span (production-readiness PROD-07): a <b>trace id</b> shared by every span
 * of one distributed request, the <b>span id</b> of the current operation, and a <b>sampled</b> flag. This is
 * the W3C Trace Context model, so it serializes to and from the standard {@code traceparent} header and
 * interoperates with any OpenTelemetry-based collector a deployer puts behind the {@link Tracer} seam.
 *
 * <p>Ids are lowercase hex: 32 chars (16 bytes) for the trace id, 16 chars (8 bytes) for the span id — the
 * W3C sizes. The trace id lines up with the PROD-03 correlation id so logs and traces cross-reference.
 */
public record SpanContext(String traceId, String spanId, boolean sampled) {

    private static final String W3C_VERSION = "00";

    public SpanContext {
        if (traceId == null || traceId.length() != 32) {
            throw new IllegalArgumentException("trace id must be 32 hex chars: " + traceId);
        }
        if (spanId == null || spanId.length() != 16) {
            throw new IllegalArgumentException("span id must be 16 hex chars: " + spanId);
        }
    }

    /** A fresh, sampled root context (new trace id + span id). */
    public static SpanContext root() {
        return new SpanContext(newTraceId(), newSpanId(), true);
    }

    /** A child of this context: same trace, a fresh span id, inheriting the sampled flag. */
    public SpanContext child() {
        return new SpanContext(traceId, newSpanId(), sampled);
    }

    /** The W3C {@code traceparent} header value for this context. */
    public String toTraceparent() {
        return W3C_VERSION + "-" + traceId + "-" + spanId + "-" + (sampled ? "01" : "00");
    }

    /**
     * Parses a W3C {@code traceparent} header, or returns {@code null} if it is absent or malformed — a bad
     * upstream header must never break the request, only start a fresh trace instead.
     */
    public static SpanContext fromTraceparent(String traceparent) {
        if (traceparent == null) {
            return null;
        }
        String[] parts = traceparent.trim().split("-");
        if (parts.length != 4 || parts[1].length() != 32 || parts[2].length() != 16) {
            return null;
        }
        if (!isHex(parts[1]) || !isHex(parts[2])) {
            return null;
        }
        boolean sampled = "01".equals(parts[3]) || "1".equals(parts[3]);
        return new SpanContext(parts[1], parts[2], sampled);
    }

    /** A trace id derived from a correlation id, so a PROD-03 id and its trace share identity where possible. */
    public static String traceIdFrom(String correlationId) {
        if (correlationId != null) {
            String hex = correlationId.replace("-", "");
            if (hex.length() >= 32 && isHex(hex.substring(0, 32))) {
                return hex.substring(0, 32).toLowerCase();
            }
        }
        return newTraceId();
    }

    static String newTraceId() {
        return (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", "").substring(0, 32);
    }

    static String newSpanId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static boolean isHex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }
}
