package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.diag.DiagnosticsRecorder;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.session.ClientSession;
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
    private static final List<RepositorySession> repositorySessions = new CopyOnWriteArrayList<>();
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

    /**
     * Publishes (or clears, with {@code null}) the connected repository session and notifies observers. This is the
     * single-connection entry point: it <em>replaces</em> the whole registry with just this session (or empties it on
     * {@code null}) and makes it the active one. The multi-server Connect flow uses {@link #addRepositorySession}
     * instead, to append a second server without dropping the first.
     */
    public static void setRepositorySession(RepositorySession session) {
        repositorySessions.clear();
        if (session != null) {
            repositorySessions.add(session);
        }
        repositorySession = session;
        notifyListeners();
    }

    /**
     * Adds a connected session to the registry as a new server root and makes it the active session (P1 multi-server;
     * drill-down {@code vellum-rcp-model-repositories-vs-emfstore.md} §9). Idempotent — re-adding a session already
     * present just re-activates it. The Model Repositories view renders one root per registered session.
     */
    public static void addRepositorySession(RepositorySession session) {
        if (session == null) {
            return;
        }
        if (!repositorySessions.contains(session)) {
            repositorySessions.add(session);
        }
        repositorySession = session;
        notifyListeners();
    }

    /**
     * Removes a session from the registry (a per-server Disconnect). The active session becomes the last remaining one,
     * or {@code null} when none remain — so the connection-dependent command enablement clears only when the very last
     * server goes away.
     */
    public static void removeRepositorySession(RepositorySession session) {
        if (session == null) {
            return;
        }
        repositorySessions.remove(session);
        if (repositorySession == session) {
            repositorySession = repositorySessions.isEmpty()
                    ? null
                    : repositorySessions.get(repositorySessions.size() - 1);
        }
        notifyListeners();
    }

    /** The active session, or {@code null} when no user is logged in. Handlers act on this one. */
    public static RepositorySession repositorySession() {
        return repositorySession;
    }

    /** A snapshot of every connected session (one per server root), in the order they were added. */
    public static List<RepositorySession> repositorySessions() {
        return List.copyOf(repositorySessions);
    }

    private static void notifyListeners() {
        for (Runnable listener : sessionListeners) {
            listener.run();
        }
    }

    /** The client-side session state machine for the current connection (ADR 0006), or {@code null} if not connected. */
    public static ClientSession clientSession() {
        RepositorySession session = repositorySession;
        return session == null ? null : session.clientSession();
    }

    /** The reachability monitor for the current connection (ADR 0006), or {@code null} if not connected. */
    public static ConnectivityMonitor connectivityMonitor() {
        RepositorySession session = repositorySession;
        return session == null ? null : session.connectivity();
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
        Supplier<T> reported = reportingConnectivity(action);
        return recorder == null ? reported.get() : recorder.around(op, projectId, reported, summary);
    }

    /**
     * Wraps a server-call action so its outcome feeds the {@link ConnectivityMonitor} (ADR 0006): a completed call —
     * even one that answers with a domain error — proves reachable, while a transport failure marks the server
     * unreachable ({@code reportFailure} classifies). Passive-first: this is how the monitor learns online/offline
     * from the calls the workbench already makes, with no extra probing while healthy. The exception is rethrown
     * unchanged so callers behave exactly as before.
     */
    private static <T> Supplier<T> reportingConnectivity(Supplier<T> action) {
        return () -> {
            ConnectivityMonitor monitor = connectivityMonitor();
            if (monitor == null) {
                return action.get();
            }
            try {
                T result = action.get();
                monitor.reportReachable();
                return result;
            } catch (RuntimeException failure) {
                monitor.reportFailure(failure);
                throw failure;
            }
        };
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
        Supplier<T> reported = reportingConnectivity(action);
        return recorder == null
                ? reported.get()
                : recorder.aroundVersioned(op, projectId, fromVersion, reported, summary, toVersion);
    }
}
