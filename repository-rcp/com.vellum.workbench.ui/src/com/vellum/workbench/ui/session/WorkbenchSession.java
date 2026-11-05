package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.diag.DiagnosticsRecorder;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.session.ClientSession;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Process-wide locator for the one {@link WorkbenchContext} the running workbench installs (drill-down
 * {@code vellum-rcp-scaffolding-and-shell.md} §8, §10). The session state and behaviour now live on the injectable
 * {@link WorkbenchContext} instance; this class exists only so the call sites the Eclipse command framework
 * instantiates with no constructor of their own — handlers, source providers, framework-created views — can reach
 * that context through a stable static entry point (ADR 0011 phase 2, the de-static keystone).
 *
 * <p>Every method here delegates to {@link #current()}; a fresh default context is created lazily the first time it
 * is touched, so the application need only {@link #install} its own context at startup when it wants to control the
 * instance (or a test can {@link #install} an isolated one and {@link #reset} between cases). Consumers that <em>can</em>
 * take a constructor argument should accept a {@link WorkbenchContext} directly rather than routing through here.
 *
 * <p>Session-change listeners may be notified off the UI thread; a listener that touches widgets must marshal onto
 * its display (as the views do).
 */
public final class WorkbenchSession {

    private static volatile WorkbenchContext context;

    private WorkbenchSession() {
    }

    /**
     * Installs the context the static accessors delegate to (the application does this once at startup). Passing
     * {@code null} detaches the current context; the next access lazily creates a fresh default one.
     */
    public static void install(WorkbenchContext ctx) {
        context = ctx;
    }

    /** The installed context, lazily creating a default one on first use so the statics are always usable. */
    public static WorkbenchContext current() {
        WorkbenchContext local = context;
        if (local == null) {
            synchronized (WorkbenchSession.class) {
                local = context;
                if (local == null) {
                    local = new WorkbenchContext();
                    context = local;
                }
            }
        }
        return local;
    }

    /** Discards the installed context (test isolation): the next access starts from a fresh default context. */
    public static void reset() {
        context = null;
    }

    // --- delegating facade (see WorkbenchContext for the contract of each method) ---

    public static void setWorkspaceView(WorkspaceView model) {
        current().setWorkspaceView(model);
    }

    public static WorkspaceView workspaceView() {
        return current().workspaceView();
    }

    public static void setRepositorySession(RepositorySession session) {
        current().setRepositorySession(session);
    }

    public static void addRepositorySession(RepositorySession session) {
        current().addRepositorySession(session);
    }

    public static void removeRepositorySession(RepositorySession session) {
        current().removeRepositorySession(session);
    }

    public static RepositorySession repositorySession() {
        return current().repositorySession();
    }

    public static List<RepositorySession> repositorySessions() {
        return current().repositorySessions();
    }

    public static ClientSession clientSession() {
        return current().clientSession();
    }

    public static ConnectivityMonitor connectivityMonitor() {
        return current().connectivityMonitor();
    }

    public static void addSessionListener(SessionListener listener) {
        current().addSessionListener(listener);
    }

    public static void removeSessionListener(SessionListener listener) {
        current().removeSessionListener(listener);
    }

    public static void setDiagnostics(DiagnosticsRecorder recorder) {
        current().setDiagnostics(recorder);
    }

    public static DiagnosticsRecorder diagnostics() {
        return current().diagnostics();
    }

    public static <T> T traced(String op, String projectId, Supplier<T> action, Function<T, String> summary) {
        return current().traced(op, projectId, action, summary);
    }

    public static <T> T tracedVersioned(String op, String projectId, String fromVersion, Supplier<T> action,
                                        Function<T, String> summary, Function<T, String> toVersion) {
        return current().tracedVersioned(op, projectId, fromVersion, action, summary, toVersion);
    }
}
