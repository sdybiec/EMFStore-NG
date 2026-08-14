package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import com.humanfactor.emf.repository.clientkit.net.ProjectSyncStatus;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncEngine;
import com.humanfactor.emf.repository.clientkit.sync.SyncEngine.PushOutcome;
import java.time.Duration;
import java.util.List;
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

    private static final SyncEngineService INSTANCE = new SyncEngineService();

    public static SyncEngineService get() {
        return INSTANCE;
    }

    private final Runnable sessionListener = this::onSessionChanged;
    private final List<BiConsumer<String, ProjectSyncStatus>> listeners = new CopyOnWriteArrayList<>();

    private RepositorySession boundSession;
    private SyncEngine engine;
    private AutoCloseable engineSubscription;
    private ExecutorService drainExecutor;
    private boolean started;

    private SyncEngineService() {
    }

    /** Begin following the session; idempotent. Called from {@code postStartup}. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        WorkbenchSession.addSessionListener(sessionListener);
        rebind();
    }

    /** Stop following the session and tear down the engine. Called from {@code preShutdown}. */
    public synchronized void stop() {
        WorkbenchSession.removeSessionListener(sessionListener);
        unbind();
        started = false;
    }

    private void onSessionChanged() {
        rebind();
    }

    private synchronized void rebind() {
        RepositorySession session = WorkbenchSession.repositorySession();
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
        engine = new SyncEngine(session.connectivity(), this::push, drainExecutor);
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
     * The outbox pusher: retry {@code projectId}'s commit with the user's {@code message}. Runs on the drain thread
     * (never the UI thread) and only reads thread-safe workspace/session state. Maps the commit result to a
     * {@link PushOutcome}: a rejected commit (the branch moved on) becomes {@link PushOutcome#CONFLICT} — it needs a
     * manual update/merge — while a transport failure becomes {@link PushOutcome#FAILED} so the reconnect drain retries.
     */
    private PushOutcome push(String projectId, String message) {
        RepositorySession session = WorkbenchSession.repositorySession();
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (session == null || workspace == null) {
            return PushOutcome.FAILED;
        }
        ProjectNode node = find(workspace, projectId);
        if (node == null || !node.state().isOnServer()) {
            return PushOutcome.NOTHING_TO_PUSH;
        }
        try {
            ProjectSpace space = node.open();
            CommitViewModel commit = new CommitViewModel(projectId, new ControllerSyncGateway(session.client(), space));
            if (!commit.canCommit()) {
                return PushOutcome.NOTHING_TO_PUSH;
            }
            String author = session.connection().session().map(UserSession::username).orElse("");
            CommitResult result = commit.commit(author, message);
            if (result.isCommitted()) {
                return PushOutcome.PUSHED;
            }
            return result.status() == CommitResult.Status.NOTHING_TO_COMMIT
                    ? PushOutcome.NOTHING_TO_PUSH
                    : PushOutcome.CONFLICT; // REJECTED — the branch moved on; the user must update/merge
        } catch (RuntimeException pushFailed) {
            return PushOutcome.FAILED; // e.g. still offline — the engine keeps it queued for the next reconnect
        }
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

    private static ProjectNode find(WorkspaceModel workspace, String projectId) {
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
