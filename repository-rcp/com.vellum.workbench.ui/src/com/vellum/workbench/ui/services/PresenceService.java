package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceListener;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceCursor;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceLocation;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceManager;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * The workbench binding of the SDK's presence (ADR&nbsp;0011 phase 2; presence-websocket-channel design note) — the
 * "also here: ana, bob" awareness the Model Explorer paints on a project row. The orchestration — the presence
 * WebSocket per checked-out project, the feature-probe, the registry, per-element locations — lives in the kit's
 * {@link PresenceManager}; this class is the thin adapter that feeds it the workbench world (from the
 * {@link WorkbenchContext} + preferences) and follows the session and workspace, calling {@link PresenceManager#resync()}
 * on every change. The Model Explorer subscribes via {@link #addListener} and reads {@link #peersIn}/{@link #peersAt}.
 */
public final class PresenceService {

    private static volatile PresenceService instance;

    /** The workbench-wide singleton, bootstrapped over the installed {@link WorkbenchContext} on first use. */
    public static PresenceService get() {
        PresenceService local = instance;
        if (local == null) {
            synchronized (PresenceService.class) {
                local = instance;
                if (local == null) {
                    local = new PresenceService(WorkbenchSession.current());
                    instance = local;
                }
            }
        }
        return local;
    }

    private final WorkbenchContext context;
    private final PresenceManager manager;
    private final SessionListener sessionListener = this::onChanged;
    private final WorkspaceListener workspaceListener = event -> onChanged();
    private boolean started;

    /** Injects the session context this service follows (the workbench installs one; a test passes its own). */
    public PresenceService(WorkbenchContext context) {
        this.context = Objects.requireNonNull(context, "context");
        this.manager = new PresenceManager(this::world);
    }

    /** Begin following the session and workspace. Idempotent. Called from {@code postStartup}. */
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
        manager.resync();
    }

    /** Close every channel and detach the listeners. Idempotent. Called from {@code preShutdown}. */
    public synchronized void shutdown() {
        started = false;
        context.removeSessionListener(sessionListener);
        WorkspaceView workspace = context.workspaceView();
        if (workspace != null) {
            workspace.removeListener(workspaceListener);
        }
        manager.close();
    }

    private void onChanged() {
        manager.resync();
    }

    /** The other users present in a project (excluding the local user). Empty when presence is off or no one else. */
    public List<String> peersIn(String projectId) {
        return manager.peersIn(projectId);
    }

    /** The other users present at a specific structure node in a project (per-element granularity). */
    public List<String> peersAt(String projectId, ModelElementId structureNode) {
        return manager.peersAt(projectId, structureNode);
    }

    /** The other users whose caret is within a structure element (character-level cursors), each with a location. */
    public List<PresenceCursor> cursorsAt(String projectId, ModelElementId element) {
        return manager.cursorsAt(projectId, element);
    }

    /** Record where the local user is now working — a structure node they selected, or {@code null} for the root. */
    public void announceHere(String projectId, ModelElementId structureNode) {
        manager.announceHere(projectId, structureNode);
    }

    /** As {@link #announceHere} but to character precision — a caret or selection within an element. */
    public void announceLocation(String projectId, PresenceLocation location) {
        manager.announceLocation(projectId, location);
    }

    /** Subscribe to presence changes (a UI refresh callback). The handle unsubscribes on close. */
    public AutoCloseable addListener(Runnable onChange) {
        return manager.addListener(onChange);
    }

    // --- the workbench world the manager reconciles against ---

    /** The current presence world: the connection (null when disconnected), the checked-out projects, and settings. */
    private PresenceManager.World world() {
        RepositorySession session = context.repositorySession();
        WorkspaceView workspace = context.workspaceView();
        boolean loaded = workspace != null && workspace.isLoaded();
        List<ProjectSpaceView> serverProjects = loaded
                ? workspace.projects().stream().filter(node -> node.state() != ProjectState.LOCAL).toList()
                : List.of();
        return new PresenceManager.World(
                session == null ? null : session.client(), loaded, serverProjects,
                Duration.ofSeconds(VellumPreferences.getPresenceHeartbeatSeconds()),
                VellumPreferences.isPresenceEnabled(), me());
    }

    private String me() {
        return context.clientSession() == null ? null : context.clientSession().username().orElse(null);
    }
}
