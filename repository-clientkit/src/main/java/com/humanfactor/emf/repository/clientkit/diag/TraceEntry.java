package com.humanfactor.emf.repository.clientkit.diag;

/**
 * One row of the Sync Trace (drill-down {@code vellum-rcp-developer-perspective.md} §3): a timed SDK operation
 * with the {@code traceId} that also travels on the wire, so a developer follows one commit from the client entry
 * to the server's span/audit.
 *
 * @param seq            monotonic sequence within the recorder
 * @param startMillis    wall-clock start
 * @param durationMillis elapsed time
 * @param op             operation name (login/share/checkout/commit/update/merge)
 * @param projectId      the project involved, or {@code null}
 * @param traceId        the W3C trace id propagated on the request (32 hex)
 * @param status         summarized outcome (e.g. COMMITTED / UPDATED / CONFLICT / ERROR)
 * @param error          true when the operation threw
 * @param detail         extra detail (e.g. an error message), or {@code null}
 */
public record TraceEntry(long seq, long startMillis, long durationMillis, String op, String projectId,
                         String traceId, String status, boolean error, String detail) {
}
