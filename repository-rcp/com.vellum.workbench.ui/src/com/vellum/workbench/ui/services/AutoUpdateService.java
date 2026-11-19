package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceListener;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.ui.host.UiExecutor;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateManager;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateReactions;
import com.humanfactor.emf.repository.clientkit.realtime.ConflictStatus;
import com.humanfactor.emf.repository.clientkit.realtime.DeferWhileDirtyGuard;
import com.humanfactor.emf.repository.clientkit.realtime.UpdateAdmission;
import com.vellum.rcp.ui.DisplayUiExecutor;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.List;
import java.util.Objects;

/**
 * The workbench binding of the SDK's realtime auto-update (ADR&nbsp;0006; ADR&nbsp;0011 phase 2). The orchestration —
 * one {@code AutoUpdater} per checked-out project, admission, headless conflict resolution, the reaction — lives in the
 * kit's {@link AutoUpdateManager}; this class is the thin adapter that feeds it the workbench world (from the
 * {@link WorkbenchContext} + preferences), binds the SWT {@link UiExecutor}/reactions, and routes conflict policy and
 * status to the RCP {@link ConflictPolicyService} / {@link SyncEngineService}. It follows the session and workspace and
 * calls {@link AutoUpdateManager#resync()} on every change; the {@code WorkbenchAdvisor} starts it at
 * {@code postStartup} and stops it at {@code preShutdown}.
 */
public final class AutoUpdateService {

    private static volatile AutoUpdateService instance;

    private final WorkbenchContext context;
    private final AutoUpdateReactions reactions; // kept for the externally-driven reloadProjectEditors (Revert)
    private final AutoUpdateManager manager;
    private final UiExecutor ui;
    private AutoCloseable syncStatus; // retries a held update when the project's own sync ends; see start()

    private final SessionListener sessionListener = this::onChanged;
    // A local model change may have opened the admission gate (a commit/revert cleared the pending edits), so re-attempt
    // any deferred auto-update before reconciling the watch set.
    private final WorkspaceListener workspaceListener = event -> onWorkspaceChanged();
    private volatile boolean enabled = true; // the realtime toggle; when false the world is empty and nothing runs
    private boolean started;

    /**
     * Injects the collaborators: the session {@code context} it follows, the {@link UiExecutor} the manager marshals
     * the model-mutating update onto, and the {@link AutoUpdateReactions} it shows the outcome through. The workbench
     * installs the SWT bindings; a headless embedder or test passes its own.
     */
    public AutoUpdateService(WorkbenchContext context, UiExecutor ui, AutoUpdateReactions reactions) {
        this.context = Objects.requireNonNull(context, "context");
        this.reactions = Objects.requireNonNull(reactions, "reactions");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.manager = new AutoUpdateManager(this::world, ui, reactions,
                new WorkbenchConflictResolution(), conflictStatus(),
                projectId -> SyncEngineService.get().isSyncing(projectId));
    }

    /** The workbench-wide singleton, bootstrapped over the installed {@link WorkbenchContext} and SWT bindings. */
    public static AutoUpdateService get() {
        AutoUpdateService local = instance;
        if (local == null) {
            synchronized (AutoUpdateService.class) {
                local = instance;
                if (local == null) {
                    local = new AutoUpdateService(WorkbenchSession.current(),
                            new DisplayUiExecutor(), new WorkbenchAutoUpdateReactions());
                    instance = local;
                }
            }
        }
        return local;
    }

    /** Whether realtime auto-update is currently on (the toggle state). */
    public synchronized boolean isEnabled() {
        return enabled;
    }

    /**
     * Turn realtime auto-update on or off (the {@code Vellum ▸ Real-time Updates} toggle). Off empties the world so the
     * manager closes every watcher; on re-establishes watchers for the checked-out projects. Persisted by the toggle
     * handler so the choice survives a restart.
     */
    public synchronized void setEnabled(boolean enabled) {
        if (this.enabled == enabled) {
            return;
        }
        this.enabled = enabled;
        manager.resync();
    }

    /** Begin following the session and workspace, and watch whatever is already checked out. Idempotent. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        context.addSessionListener(sessionListener);
        WorkspaceView workspace = context.workspaceView();
        if (workspace != null) {
            workspace.addListener(workspaceListener);
        }
        // An update that arrived during this client's own commit, update or sync of the project is held, not
        // dropped, and the end of that sync is a change of the project's status. Any status change retries it; one
        // that is still syncing just holds it again. Marshalled, because a handler clears its mark in a finally on
        // the UI thread and the retried update should not run nested inside that handler.
        syncStatus = SyncEngineService.get().addStatusListener(
                (projectId, status) -> ui.async(() -> manager.retryDeferred(projectId)));
        manager.resync();
    }

    /** Stop every watcher and detach the listeners. Idempotent. */
    public synchronized void shutdown() {
        started = false;
        context.removeSessionListener(sessionListener);
        WorkspaceView workspace = context.workspaceView();
        if (workspace != null) {
            workspace.removeListener(workspaceListener);
        }
        if (syncStatus != null) {
            try {
                syncStatus.close();
            } catch (Exception ignored) {
                // a listener-set removal; nothing to report
            }
            syncStatus = null;
        }
        manager.close();
    }

    private void onChanged() {
        manager.resync();
    }

    private void onWorkspaceChanged() {
        manager.retryDeferredAll();
        manager.resync();
    }

    /** Whether {@code projectId} is being watched, so a remote commit made from now on reaches it. See the manager's. */
    public boolean isWatching(String projectId) {
        return manager.isWatching(projectId);
    }

    /** Re-attempt a deferred auto-update for one project if the admission gate has since opened. UI-thread. */
    public void retryDeferred(String projectId) {
        manager.retryDeferred(projectId);
    }

    /**
     * Re-materialize open editors live-editing {@code projectId} from the current project space — e.g. after a Revert
     * discards the pending edits, so the editor rebuilds from the restored base state. UI-thread.
     */
    public void reloadProjectEditors(String projectId) {
        reactions.reloadEditors(projectId);
    }

    // --- the workbench world the manager reconciles against ---

    /** The current auto-update world, or {@code null} when toggled off, disconnected, or the workspace is not loaded. */
    private AutoUpdateManager.World world() {
        if (!enabled) {
            return null;
        }
        RepositorySession session = context.repositorySession();
        WorkspaceView workspace = context.workspaceView();
        if (session == null || workspace == null || !workspace.isLoaded()) {
            return null;
        }
        List<ProjectSpaceView> serverProjects = workspace.projects().stream()
                .filter(node -> node.state() != ProjectState.LOCAL)
                .toList();
        return new AutoUpdateManager.World(session.client(), serverProjects, admissionFromPreferences());
    }

    /**
     * The realtime admission policy (ADR&nbsp;0006 §10.4), from the preference. {@code defer} holds an incoming update
     * back while the project has uncommitted edits (it re-attempts on the next commit/revert); the default applies
     * immediately, the historical behaviour.
     */
    private static UpdateAdmission admissionFromPreferences() {
        String mode = VellumPreferences.getAdmission();
        return "defer".equals(mode) ? new DeferWhileDirtyGuard() : UpdateAdmission.applyImmediately();
    }

    /** Binds the manager's conflict-status seam to the sync engine's per-project badges. */
    private static ConflictStatus conflictStatus() {
        return new ConflictStatus() {
            @Override public void markConflicted(String projectId) {
                SyncEngineService.get().markConflicted(projectId);
            }
            @Override public void clearConflicted(String projectId) {
                SyncEngineService.get().clearConflicted(projectId);
            }
        };
    }
}
