package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.diag.DiagnosticsRecorder;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Holds the session-wide singletons for the running workbench (drill-down
 * {@code vellum-rcp-scaffolding-and-shell.md} §8, §10): the local {@link WorkspaceModel} the application advisor
 * restores at startup, and the {@link RepositorySession} the Connect flow publishes once a user logs in. UI parts
 * (Model Explorer, Model Repositories, History Browser) read them, and observe {@link #addSessionListener session
 * changes} so they populate when a connection appears and clear when it goes away. Kept in the UI bundle so the app
 * bundle (which depends on UI) can set the workspace model without the UI depending back on the app.
 *
 * <p>Session-change listeners may be notified off the UI thread; a listener that touches widgets must marshal onto
 * its display (as the views do).
 */
public final class WorkbenchSession {

    private static volatile WorkspaceModel workspaceModel;
    private static volatile RepositorySession repositorySession;
    private static volatile DiagnosticsRecorder diagnostics;
    private static final List<Runnable> sessionListeners = new CopyOnWriteArrayList<>();

    private WorkbenchSession() {
    }

    /**
     * Publishes (or clears, with {@code null}) the local workspace model and notifies observers. The advisor restores
     * and sets this in {@code postStartup} — after the views are created — so parts that read it must (re)bind when
     * this fires, not only at part-creation time.
     */
    public static void setWorkspaceModel(WorkspaceModel model) {
        workspaceModel = model;
        for (Runnable listener : sessionListeners) {
            listener.run();
        }
    }

    /** The active model, or {@code null} before {@code postStartup} has restored it. */
    public static WorkspaceModel workspaceModel() {
        return workspaceModel;
    }

    /** Publishes (or clears, with {@code null}) the connected repository session and notifies observers. */
    public static void setRepositorySession(RepositorySession session) {
        repositorySession = session;
        for (Runnable listener : sessionListeners) {
            listener.run();
        }
    }

    /** The connected session, or {@code null} when no user is logged in. */
    public static RepositorySession repositorySession() {
        return repositorySession;
    }

    /** Registers a listener fired whenever the repository session is published or cleared. */
    public static void addSessionListener(Runnable listener) {
        sessionListeners.add(listener);
    }

    public static void removeSessionListener(Runnable listener) {
        sessionListeners.remove(listener);
    }

    /**
     * Publishes (or clears, with {@code null}) the session-wide Sync Trace recorder (M10; drill-down
     * {@code vellum-rcp-developer-perspective.md} §3). The Developer perspective's Sync Trace view installs a
     * recorder when it opens and clears it when it closes, so the action layer records a {@link DiagnosticsRecorder}
     * trace entry only while that view is live — the Modeling perspective leaves this {@code null} and pays nothing.
     */
    public static void setDiagnostics(DiagnosticsRecorder recorder) {
        diagnostics = recorder;
    }

    /** The active Sync Trace recorder, or {@code null} when the Developer perspective is not observing. */
    public static DiagnosticsRecorder diagnostics() {
        return diagnostics;
    }

    /**
     * Runs {@code action} through the Sync Trace recorder when one is installed, and directly otherwise — so an
     * action (commit/update/merge) is timed and traced only while the Developer perspective is observing, and the
     * Modeling perspective runs the identical call with no wrapping. {@code summary} labels the successful outcome
     * (e.g. the result status); a thrown exception is recorded as an error by the recorder and rethrown unchanged.
     */
    public static <T> T traced(String op, String projectId, Supplier<T> action, Function<T, String> summary) {
        DiagnosticsRecorder recorder = diagnostics;
        return recorder == null ? action.get() : recorder.around(op, projectId, action, summary);
    }

    /**
     * Like {@link #traced} but for an operation that lands a new version (M10 §5 correlation): {@code fromVersion}
     * is the base known before the call, and {@code toVersion} extracts the version the result produced — so the
     * recorded trace row carries the range the Change-Package Inspector jumps to. Runs unwrapped (and unversioned)
     * when no recorder is installed, so the Modeling perspective still pays nothing.
     */
    public static <T> T tracedVersioned(String op, String projectId, String fromVersion, Supplier<T> action,
                                        Function<T, String> summary, Function<T, String> toVersion) {
        DiagnosticsRecorder recorder = diagnostics;
        return recorder == null
                ? action.get()
                : recorder.aroundVersioned(op, projectId, fromVersion, action, summary, toVersion);
    }
}
