package com.humanfactor.emf.repository.clientkit.diag;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.Objects;

/**
 * The correlation payoff for persona #2 (drill-down {@code vellum-rcp-developer-perspective.md} §5): a single
 * {@link TraceEntry} links the three Developer-perspective views and the server. This SWT-free value type derives,
 * from one trace row, the two things the other surfaces need — so the correlation logic is headless and testable and
 * the RCP views are thin.
 *
 * <ul>
 *   <li><b>Inspector (exact).</b> {@link #hasChangePackage()} rows carry a {@link #from()}→{@link #to()} version
 *       range, so the Change-Package Inspector can fetch {@code getChanges(projectId, from, to)} and show exactly
 *       what the commit/update sent.</li>
 *   <li><b>Server audit (exact, with a fallback).</b> {@link #matchesAudit(AuditEvent)} first keys on the
 *       {@link AuditEvent#traceId()} the server now stamps from the request's propagated {@code traceparent} — an
 *       exact match with this row's {@link #traceId()}. For an event with no trace id (a background job, or a trail
 *       recorded before trace capture) it falls back to the heuristic of the resulting version id appearing in the
 *       event's target or detail. {@link #traceId()} is always exposed for a manual server-log grep.</li>
 * </ul>
 */
public final class TraceCorrelation {

    private final TraceEntry entry;

    public TraceCorrelation(TraceEntry entry) {
        this.entry = Objects.requireNonNull(entry, "entry");
    }

    public TraceEntry entry() {
        return entry;
    }

    public String projectId() {
        return entry.projectId();
    }

    /** The W3C trace id — the exact key for correlating against the server's own logs. */
    public String traceId() {
        return entry.traceId();
    }

    /** True when this row maps to a fetchable server change package (a versioned op with a complete range). */
    public boolean hasChangePackage() {
        return entry.hasChangePackage();
    }

    /** The base version the change applied onto. Only meaningful when {@link #hasChangePackage()}. */
    public VersionId from() {
        return entry.fromVersion() == null ? null : new VersionId(entry.fromVersion());
    }

    /** The version the change produced. Only meaningful when {@link #hasChangePackage()}. */
    public VersionId to() {
        return entry.toVersion() == null ? null : new VersionId(entry.toVersion());
    }

    /**
     * Matches a server audit record to this trace row. The exact key is the {@code traceId}: when the audit event
     * carries one (stamped by the server from the request's {@code traceparent}) it must equal this row's trace id.
     * When the event has no trace id — a background job, or a trail recorded before trace capture — it falls back to
     * the heuristic that the resulting version id appears in the event's {@code target} or {@code detail}.
     */
    public boolean matchesAudit(AuditEvent event) {
        if (event == null) {
            return false;
        }
        String rowTrace = entry.traceId();
        if (event.traceId() != null && rowTrace != null) {
            return event.traceId().equals(rowTrace); // exact: same request produced both the trace row and the audit
        }
        String version = entry.toVersion();
        return version != null && (contains(event.target(), version) || contains(event.detail(), version));
    }

    private static boolean contains(String haystack, String needle) {
        return haystack != null && haystack.contains(needle);
    }
}
