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
 *   <li><b>Server audit (best-effort).</b> The persisted {@link AuditEvent} carries no {@code traceId}, so
 *       {@link #matchesAudit(AuditEvent)} keys on the resulting version id appearing in the event's target or
 *       detail. Exact server correlation is by the {@link #traceId()} against the server's own logs — the value this
 *       type always surfaces for a manual grep (§5's "or server logs by traceId").</li>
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
     * Best-effort match of a server audit record to this trace row: true when the resulting version id appears in
     * the event's {@code target} or {@code detail}. Audit records carry no trace id, so this is a heuristic; the
     * authoritative correlation is {@link #traceId()} against the server logs.
     */
    public boolean matchesAudit(AuditEvent event) {
        String version = entry.toVersion();
        if (version == null || event == null) {
            return false;
        }
        return contains(event.target(), version) || contains(event.detail(), version);
    }

    private static boolean contains(String haystack, String needle) {
        return haystack != null && haystack.contains(needle);
    }
}
