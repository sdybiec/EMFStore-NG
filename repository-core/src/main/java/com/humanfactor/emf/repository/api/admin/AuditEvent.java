package com.humanfactor.emf.repository.api.admin;

/**
 * One append-only audit record of a privileged action (spec §13.1, §13.5): who did what,
 * to which target, when — and, when the action was driven by a client request, the W3C
 * {@code traceId} that request propagated ({@code traceparent}), so an audit entry correlates
 * exactly with the client-side Sync Trace and the server span/logs
 * (drill-down {@code vellum-rcp-developer-perspective.md} §5). {@code traceId} is {@code null}
 * for actions with no request context (background jobs: retention, tenant lifecycle, campaigns).
 */
public record AuditEvent(String actor, long timestamp, String action, String target, String detail,
                         String traceId) {

    /** An event with no request trace context (background jobs, or callers that predate trace capture). */
    public AuditEvent(String actor, long timestamp, String action, String target, String detail) {
        this(actor, timestamp, action, target, detail, null);
    }

    /** A copy of this event stamped with {@code traceId} — used to capture the request's trace at record time. */
    public AuditEvent withTraceId(String traceId) {
        return new AuditEvent(actor, timestamp, action, target, detail, traceId);
    }
}
