package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.ui.host.UiExecutor;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import com.humanfactor.emf.repository.clientkit.net.ProjectSyncStatus;
import com.humanfactor.emf.repository.clientkit.sync.OutboxPusher;
import com.humanfactor.emf.repository.clientkit.sync.SyncEngine;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.vellum.rcp.ui.DisplayUiExecutor;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;

/**
 * Owns the offline-first {@link SyncEngine} for the running workbench (ADR&nbsp;0006, Phase&nbsp;3) — the RCP
 * counterpart of {@link AutoUpdateService}. It follows the {@link WorkbenchSession session}: when a connection is
 * published it builds an engine over that connection's {@code ConnectivityMonitor}, starts a low-frequency
 * reachability heartbeat, and defines the outbox {@link SyncEngine.Pusher} as an <em>idempotent commit retry</em>;
 * when the session goes away it tears the engine down.
 *
 * <p>The pusher never invents a commit: it retries the exact commit the user requested while offline (the same log
 * message), and the durable, write-ahead commit token de-duplicates it exactly-once. The handlers feed the engine the
 * transient {@code syncing}/{@code conflicted} signals (a commit in flight, an update that produced conflicts), and
 * enqueue a failed-offline commit for the reconnect drain; the Model Explorer reads the resulting
 * {@link ProjectSyncStatus} for its badges. Listeners registered here persist across engine rebuilds, so a view need
 * not re-subscribe on every reconnect.
 */
public final class SyncEngineService {

    private static volatile SyncEngineService instance;

    /** The workbench-wide singleton, bootstrapped over the installed {@link WorkbenchContext} on first use. */
    public static SyncEngineService get() {
        SyncEngineService local = instance;
        if (local == null) {
            synchronized (SyncEngineService.class) {
                local = instance;
                if (local == null) {
                    local = new SyncEngineService(WorkbenchSession.current(), new DisplayUiExecutor());
                    instance = local;
                }
            }
        }
        return local;
    }

    private final WorkbenchContext context;
    private final OutboxPusher pusher; // the relocated SDK retry; serializes its model mutation via the UiExecutor
    private final SessionListener sessionListener = this::onSessionChanged;
    private final List<BiConsumer<String, ProjectSyncStatus>> listeners = new CopyOnWriteArrayList<>();

    private RepositorySession boundSession;
    private SyncEngine engine;
    private AutoCloseable engineSubscription;
    private ExecutorService drainExecutor;
    private boolean started;

    /**
     * Injects the session {@code context} this service follows and the {@link UiExecutor} its rejected-commit
     * resolve-then-recommit serializes model mutation through. The workbench installs the SWT bindings; a test passes
     * its own.
     */
    public SyncEngineService(WorkbenchContext context, UiExecutor ui) {
        this.context = Objects.requireNonNull(context, "context");
        this.pusher = new OutboxPusher(projectSource(), new WorkbenchConflictResolution(),
                Objects.requireNonNull(ui, "ui"));
    }

    /** Begin following the session; idempotent. Called from {@code postStartup}. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        context.addSessionListener(sessionListener);
        rebind();
    }

    /** Stop following the session and tear down the engine. Called from {@code preShutdown}. */
    public synchronized void stop() {
        context.removeSessionListener(sessionListener);
        unbind();
        started = false;
    }

    private void onSessionChanged() {
        rebind();
    }

    private synchronized void rebind() {
        RepositorySession session = context.repositorySession();
        if (session == boundSession) {
            return;
        }
        unbind();
        if (session == null || session.connectivity() == null) {
            return;
        }
        boundSession = session;
        drainExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "vellum-sync-outbox");
            thread.setDaemon(true);
            return thread;
        });
        engine = new SyncEngine(session.connectivity(), pusher, drainExecutor);
        engineSubscription = engine.addStatusListener(this::fire); // forward to our persistent listeners
        engine.startHeartbeat(Duration.ofSeconds(20));
    }

    private synchronized void unbind() {
        close(engineSubscription);
        engineSubscription = null;
        if (engine != null) {
            engine.close();
            engine = null;
        }
        if (drainExecutor != null) {
            drainExecutor.shutdownNow();
            drainExecutor = null;
        }
        boundSession = null;
    }

    /**
     * Binds the SDK {@link OutboxPusher}'s {@link OutboxPusher.ProjectSource} to the live workbench session and
     * workspace: the current connection's transport client, the workspace node for a project, and the committing
     * username. Read live on each retry (on the drain thread), so a reconnect to a different server is picked up.
     */
    private OutboxPusher.ProjectSource projectSource() {
        return new OutboxPusher.ProjectSource() {
            @Override public RepositoryHttpClient client() {
                RepositorySession session = context.repositorySession();
                return session == null ? null : session.client();
            }
            @Override public ProjectSpaceView project(String projectId) {
                WorkspaceView workspace = context.workspaceView();
                return workspace == null ? null : find(workspace, projectId);
            }
            @Override public String author() {
                RepositorySession session = context.repositorySession();
                return session == null ? ""
                        : session.connection().session().map(UserSession::username).orElse("");
            }
        };
    }

    // ---- accessors the handlers, label provider, and views use ----------------

    /** The badge status for a project row, given its live pending state. Falls back sensibly when not connected. */
    public synchronized ProjectSyncStatus status(String projectId, boolean dirty) {
        return engine != null
                ? engine.status(projectId, dirty)
                : (dirty ? ProjectSyncStatus.DIRTY : ProjectSyncStatus.SYNCED);
    }

    /** Queue a commit the user made while offline, to be retried on reconnect. */
    public synchronized void requestPush(String projectId, String message) {
        if (engine != null) {
            engine.requestPush(projectId, message);
        }
    }

    public synchronized void markSyncing(String projectId) {
        if (engine != null) {
            engine.markSyncing(projectId);
        }
    }

    /** Whether a commit, update, sync or outbox push of {@code projectId} is in flight; false while not connected. */
    public synchronized boolean isSyncing(String projectId) {
        return engine != null && engine.isSyncing(projectId);
    }

    public synchronized void clearSyncing(String projectId) {
        if (engine != null) {
            engine.clearSyncing(projectId);
        }
    }

    public synchronized void markConflicted(String projectId) {
        if (engine != null) {
            engine.markConflicted(projectId);
        }
    }

    public synchronized void clearConflicted(String projectId) {
        if (engine != null) {
            engine.clearConflicted(projectId);
        }
    }

    /** Actively re-check reachability (a "Reconnect" action); a return to ONLINE drains the outbox. */
    public synchronized Connectivity reconnectNow() {
        return engine != null ? engine.reconnectNow() : null;
    }

    /** Subscribe to per-project status changes; the subscription survives engine rebuilds. */
    public AutoCloseable addStatusListener(BiConsumer<String, ProjectSyncStatus> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void fire(String projectId, ProjectSyncStatus status) {
        for (BiConsumer<String, ProjectSyncStatus> listener : listeners) {
            try {
                listener.accept(projectId, status);
            } catch (RuntimeException ignored) {
                // a listener must never break the engine's forwarding
            }
        }
    }

    private static ProjectSpaceView find(WorkspaceView workspace, String projectId) {
        return workspace.projects().stream()
                .filter(node -> node.projectId().equals(projectId))
                .findFirst()
                .orElse(null);
    }

    private static void close(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) {
                // best-effort
            }
        }
    }
}
