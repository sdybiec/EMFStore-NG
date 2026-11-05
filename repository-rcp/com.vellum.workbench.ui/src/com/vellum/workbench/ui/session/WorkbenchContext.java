package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.diag.DiagnosticsRecorder;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.session.ClientSession;
import com.vellum.workbench.ui.logging.PlatformLog;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The session-wide state of one running workbench (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §8, §10),
 * as an ordinary injectable object: the local {@link WorkspaceView} the advisor restores at startup, the registry of
 * connected {@link RepositorySession}s the Connect flow publishes, the active session, the optional Sync-Trace
 * {@link DiagnosticsRecorder}, and the observers that repopulate when a connection appears or clears.
 *
 * <p>This is the de-static-ed heart of the former {@code WorkbenchSession} god-singleton (ADR 0011 phase 2): all the
 * mutable state and behaviour live here on an instance, so services, the source provider, and tests can hold or
 * construct a context directly instead of reaching into process-wide statics. {@link WorkbenchSession} remains as a
 * thin, framework-facing locator over the one context the running application installs, for the call sites the
 * Eclipse command framework instantiates with no constructor of their own.
 *
 * <p>Session-change listeners may be notified off the UI thread; a listener that touches widgets must marshal onto
 * its display (as the views do). That is {@link SessionListener}'s contract, and it is named rather than raw
 * {@code Runnable} so the contract can be derived from bytecode instead of read from twelve call sites — see
 * that interface for the commit in which reading them went wrong.
 *
 * <p><b>Why this exists</b> is a story worth reading before changing it: eleven SWTBot UI tests passed alone and
 * failed together, because a sibling unit test swapped the process-wide session state out from under views that
 * were already watching it, stranding them on an abandoned context. See
 * {@code docs/published/the-stranded-context.html} — the postmortem behind this refactor. It is also why
 * {@code WorkbenchContextTest} snapshots and restores the ambient context rather than nulling it.
 */
public final class WorkbenchContext {

    // ADR 0010: OSGi Log Service. Only notifyListeners uses it, and only to keep a failing listener from
    // taking the publish down with it -- see that method for why the failure is logged rather than swallowed.
    private static final PlatformLog LOG = PlatformLog.forClass(WorkbenchContext.class);

    private volatile WorkspaceView workspaceView;
    private volatile RepositorySession repositorySession;
    private volatile DiagnosticsRecorder diagnostics;
    private final List<RepositorySession> repositorySessions = new CopyOnWriteArrayList<>();
    private final List<SessionListener> sessionListeners = new CopyOnWriteArrayList<>();

    /**
     * Publishes (or clears, with {@code null}) the local workspace model and notifies observers. The advisor restores
     * and sets this in {@code postStartup} — after the views are created — so parts that read it must (re)bind when
     * this fires, not only at part-creation time.
     */
    public void setWorkspaceView(WorkspaceView model) {
        workspaceView = model;
        notifyListeners();
    }

    /** The active model, or {@code null} before {@code postStartup} has restored it. */
    public WorkspaceView workspaceView() {
        return workspaceView;
    }

    /**
     * Publishes (or clears, with {@code null}) the connected repository session and notifies observers. This is the
     * single-connection entry point: it <em>replaces</em> the whole registry with just this session (or empties it on
     * {@code null}) and makes it the active one. The multi-server Connect flow uses {@link #addRepositorySession}
     * instead, to append a second server without dropping the first.
     */
    public void setRepositorySession(RepositorySession session) {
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
    public void addRepositorySession(RepositorySession session) {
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
    public void removeRepositorySession(RepositorySession session) {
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
    public RepositorySession repositorySession() {
        return repositorySession;
    }

    /** A snapshot of every connected session (one per server root), in the order they were added. */
    public List<RepositorySession> repositorySessions() {
        return List.copyOf(repositorySessions);
    }

    /**
     * Tell every listener, and let one failure cost only that listener.
     *
     * <h2>Why each is isolated, which it was not</h2>
     * This was a bare loop, so the first listener to throw took the rest of them with it <em>and</em> the
     * publisher: a session arrived, three of twelve views rebound, and the caller got somebody else's exception
     * from the middle of {@code setRepositorySession}. The listeners are independent by construction — views,
     * services, a source provider, a status item — and none of them is the others' business.
     *
     * <p>The sibling loop one layer out already knew this. {@code LocalServer.fire()} catches per listener with
     * the comment <i>"a listener (e.g. a disposed source provider during shutdown) must not block server
     * teardown"</i>, which names the very case that bites here too: shutdown disposes parts in an order nobody
     * controls, so a listener firing against a half-disposed view is ordinary rather than exceptional. The same
     * hazard was guarded in one of two places.
     *
     * <h2>And why swallowing is logged rather than silent</h2>
     * A notification loop that eats exceptions hides real defects, which is the honest argument against doing
     * this at all. So nothing is eaten: each failure goes to the workbench {@code .log} with the listener that
     * raised it, and the publish continues. That is the trade the platform itself makes for
     * {@code SafeRunnable}, and it is the one case where "carry on" beats "fail fast" — the alternative is a
     * workbench whose session state is published to an arbitrary prefix of its observers.
     *
     * <p>{@link Error} is NOT caught. An {@code OutOfMemoryError} or a {@code LinkageError} is not a listener
     * misbehaving; it is the JVM telling the caller something, and swallowing it would be the kind of silence
     * this javadoc argues against.
     */
    private void notifyListeners() {
        for (SessionListener listener : sessionListeners) {
            try {
                listener.onSessionChanged();
            } catch (RuntimeException failed) {
                LOG.error("A session listener failed and the publish continued without it: "
                        + listener.getClass().getName(), failed);
            }
        }
    }

    /** The client-side session state machine for the current connection (ADR 0006), or {@code null} if not connected. */
    public ClientSession clientSession() {
        RepositorySession session = repositorySession;
        return session == null ? null : session.clientSession();
    }

    /** The reachability monitor for the current connection (ADR 0006), or {@code null} if not connected. */
    public ConnectivityMonitor connectivityMonitor() {
        RepositorySession session = repositorySession;
        return session == null ? null : session.connectivity();
    }

    /** Registers a listener fired whenever the repository session is published or cleared. */
    public void addSessionListener(SessionListener listener) {
        sessionListeners.add(listener);
    }

    public void removeSessionListener(SessionListener listener) {
        sessionListeners.remove(listener);
    }

    /**
     * Publishes (or clears, with {@code null}) the session-wide Sync Trace recorder (M10; drill-down
     * {@code vellum-rcp-developer-perspective.md} §3). The Developer perspective's Sync Trace view installs a
     * recorder when it opens and clears it when it closes, so the action layer records a {@link DiagnosticsRecorder}
     * trace entry only while that view is live — the Modeling perspective leaves this {@code null} and pays nothing.
     */
    public void setDiagnostics(DiagnosticsRecorder recorder) {
        diagnostics = recorder;
    }

    /** The active Sync Trace recorder, or {@code null} when the Developer perspective is not observing. */
    public DiagnosticsRecorder diagnostics() {
        return diagnostics;
    }

    /**
     * Runs {@code action} through the Sync Trace recorder when one is installed, and directly otherwise — so an
     * action (commit/update/merge) is timed and traced only while the Developer perspective is observing, and the
     * Modeling perspective runs the identical call with no wrapping. {@code summary} labels the successful outcome
     * (e.g. the result status); a thrown exception is recorded as an error by the recorder and rethrown unchanged.
     */
    public <T> T traced(String op, String projectId, Supplier<T> action, Function<T, String> summary) {
        DiagnosticsRecorder recorder = diagnostics;
        Supplier<T> reported = reportingConnectivity(action);
        return recorder == null ? reported.get() : recorder.around(op, projectId, reported, summary);
    }

    /**
     * Like {@link #traced} but for an operation that lands a new version (M10 §5 correlation): {@code fromVersion}
     * is the base known before the call, and {@code toVersion} extracts the version the result produced — so the
     * recorded trace row carries the range the Change-Package Inspector jumps to. Runs unwrapped (and unversioned)
     * when no recorder is installed, so the Modeling perspective still pays nothing.
     */
    public <T> T tracedVersioned(String op, String projectId, String fromVersion, Supplier<T> action,
                                 Function<T, String> summary, Function<T, String> toVersion) {
        DiagnosticsRecorder recorder = diagnostics;
        Supplier<T> reported = reportingConnectivity(action);
        return recorder == null
                ? reported.get()
                : recorder.aroundVersioned(op, projectId, fromVersion, reported, summary, toVersion);
    }

    /**
     * Wraps a server-call action so its outcome feeds the {@link ConnectivityMonitor} (ADR 0006): a completed call —
     * even one that answers with a domain error — proves reachable, while a transport failure marks the server
     * unreachable ({@code reportFailure} classifies). Passive-first: this is how the monitor learns online/offline
     * from the calls the workbench already makes, with no extra probing while healthy. The exception is rethrown
     * unchanged so callers behave exactly as before.
     */
    private <T> Supplier<T> reportingConnectivity(Supplier<T> action) {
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
}
