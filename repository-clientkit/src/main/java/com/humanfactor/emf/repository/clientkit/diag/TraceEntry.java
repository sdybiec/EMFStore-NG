package com.humanfactor.emf.repository.clientkit.diag;

/**
 * One row of the Sync Trace (drill-down {@code vellum-rcp-developer-perspective.md} §3): a timed SDK operation
 * with the {@code traceId} that also travels on the wire, so a developer follows one commit from the client entry
 * to the server's span/audit.
 *
 * <p>For an operation that lands a new version (commit/update/merge), {@code fromVersion} and {@code toVersion}
 * capture the version range it produced — the correlation key the Developer perspective uses to jump from a trace
 * row to the exact change package it sent (§5), fetched as {@code getChanges(projectId, fromVersion, toVersion)}.
 * Both are {@code null} for operations that do not move the head (login, a no-op update, an error).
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
 * @param fromVersion    the base version the change applied onto, or {@code null}
 * @param toVersion      the version the change produced, or {@code null}
 */
public record TraceEntry(long seq, long startMillis, long durationMillis, String op, String projectId,
                         String traceId, String status, boolean error, String detail,
                         String fromVersion, String toVersion) {

    /**
     * True when this row maps to a server-side change package — a versioned operation on a known project with a
     * complete {@code fromVersion}→{@code toVersion} range — so the Change-Package Inspector can fetch and show
     * exactly what it sent.
     */
    public boolean hasChangePackage() {
        return projectId != null && fromVersion != null && toVersion != null;
    }
}
