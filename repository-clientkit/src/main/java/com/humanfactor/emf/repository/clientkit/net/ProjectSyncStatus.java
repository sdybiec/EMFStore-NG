package com.humanfactor.emf.repository.clientkit.net;

import com.humanfactor.emf.repository.clientkit.net.ConnectionStatus.Severity;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;

/**
 * The per-project liveness status shown as a badge in the Model Explorer / Model Repositories rows (ADR&nbsp;0006,
 * Phase&nbsp;2). It is a <em>derived projection</em> — not new stored state — orthogonal to
 * {@link com.humanfactor.emf.repository.clientkit.ProjectState ProjectState} (which records provenance:
 * LOCAL/SHARED/CHECKED_OUT). Liveness is computed from the project's pending changes, the workspace-wide
 * {@link ConnectivityMonitor} state, and the transient sync/conflict signals the sync flow raises.
 *
 * <p>Applies to a project that lives on a server; a purely {@code LOCAL} project has nothing to synchronize, so the
 * decorator does not badge it. Precedence, most-urgent first: an unresolved {@link #CONFLICTED conflict} needs the
 * user; an in-flight {@link #SYNCING sync} explains the pause; {@linkplain #DIRTY pending} changes are
 * {@link #OFFLINE} when the server is unreachable (they cannot be pushed yet) and simply {@link #DIRTY} otherwise; a
 * project with nothing pending is {@link #SYNCED} — the quiet, normal state a badge should not clutter the row with.
 */
public enum ProjectSyncStatus {

    /** In step with the server — nothing pending. The quiet default; not shown as a badge. */
    SYNCED("Synced", Severity.OK),
    /** Local changes pending, not yet committed (the server is reachable). */
    DIRTY("Modified", Severity.WARN),
    /** A commit / update / sync is in flight. */
    SYNCING("Syncing…", Severity.WARN),
    /** Local changes pending while the server is unreachable — the push is deferred until it returns. */
    OFFLINE("Offline", Severity.WARN),
    /** An update produced conflicts that are not yet resolved — needs the user (Merge Wizard). */
    CONFLICTED("Conflict", Severity.ERROR);

    private final String label;
    private final Severity severity;

    ProjectSyncStatus(String label, Severity severity) {
        this.label = label;
        this.severity = severity;
    }

    public String label() {
        return label;
    }

    public Severity severity() {
        return severity;
    }

    /** SYNCED is the normal state; a row badge should be shown only for the others. */
    public boolean isSynced() {
        return this == SYNCED;
    }

    /**
     * Derive the status for a server-backed project. {@code dirty} = has pending operations; {@code conflicted} =
     * the last update left unresolved conflicts; {@code syncing} = a sync is running now; {@code connectivity} = the
     * workspace-wide reachability ({@code null} treated as {@link Connectivity#ONLINE}).
     */
    public static ProjectSyncStatus of(boolean dirty, boolean conflicted, boolean syncing, Connectivity connectivity) {
        if (conflicted) {
            return CONFLICTED;
        }
        if (syncing) {
            return SYNCING;
        }
        if (dirty) {
            return connectivity == Connectivity.OFFLINE ? OFFLINE : DIRTY;
        }
        return SYNCED;
    }
}
