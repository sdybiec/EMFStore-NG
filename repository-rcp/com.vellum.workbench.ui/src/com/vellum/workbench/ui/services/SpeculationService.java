package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceListener;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationManager;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculativeView;
import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The workbench binding of the SDK's speculative previews (offline-client spec §10.6; ADR 0006 phase 5) — the
 * "ana is editing: …" decoration the Model Explorer paints while a peer's change is still forming, and the
 * collision warning that arrives before they commit.
 *
 * <p>The orchestration — a channel per checked-out project, the feature-probe, publishing the local pending
 * operations, the §10.6 rebase — lives in the kit's {@link SpeculationManager}. This class is the thin adapter that
 * feeds it the workbench world and follows the session and workspace, exactly as {@link PresenceService} does for
 * presence. The Model Explorer subscribes via {@link #addListener} and reads {@link #summaryFor}/{@link #collidesIn}.
 *
 * <p><b>Off unless the user asked for it.</b> {@link VellumPreferences#isSpeculationEnabled()} defaults to false,
 * because participating publishes this user's uncommitted operations to everyone with READ on the project. The
 * adapter passes that preference straight through as the manager's participation flag, so turning it off stops both
 * showing and publishing.
 */
public final class SpeculationService {

    private static volatile SpeculationService instance;

    /** The workbench-wide singleton, bootstrapped over the installed {@link WorkbenchContext} on first use. */
    public static SpeculationService get() {
        SpeculationService local = instance;
        if (local == null) {
            synchronized (SpeculationService.class) {
                local = instance;
                if (local == null) {
                    local = new SpeculationService(WorkbenchSession.current());
                    instance = local;
                }
            }
        }
        return local;
    }

    private final WorkbenchContext context;
    private final SpeculationManager manager;
    private final SessionListener sessionListener = this::onChanged;
    private final WorkspaceListener workspaceListener = event -> onChanged();
    private boolean started;

    /** Injects the session context this service follows (the workbench installs one; a test passes its own). */
    public SpeculationService(WorkbenchContext context) {
        this.context = Objects.requireNonNull(context, "context");
        this.manager = new SpeculationManager(this::world);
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

    /**
     * Re-reconcile on any session or workspace change.
     *
     * <p>This is also the trigger that ends a stream on commit: clearing the pending list is not an <em>edit</em>, so
     * the kit's per-keystroke listener does not fire for it, and without a resync a committed change would stay
     * previewed on every other screen.
     */
    private void onChanged() {
        manager.resync();
    }

    /** The peers with an edit in flight in a project (excluding the local user). Empty when speculation is off. */
    public List<String> speculatingIn(String projectId) {
        return manager.speculatingIn(projectId);
    }

    /** One line per peer mid-edit in a project — who is editing, what, and whether it collides. */
    public List<String> summariesIn(String projectId) {
        List<String> lines = new ArrayList<>();
        for (SpeculativeView view : manager.viewsIn(projectId)) {
            if (!view.isEmpty()) {
                lines.add(view.summary(RENDERER));
            }
        }
        return List.copyOf(lines);
    }

    /**
     * The decoration for one element row, or {@code null} when no peer's in-flight edit touches it.
     *
     * <p>{@code null} rather than an empty string so a caller cannot append nothing and widen every row — the quiet
     * default that presence uses for the same reason.
     */
    public String summaryFor(String projectId, ModelElementId element) {
        List<SpeculativeView> at = manager.viewsAt(projectId, element);
        if (at.isEmpty()) {
            return null;
        }
        List<String> lines = new ArrayList<>();
        for (SpeculativeView view : at) {
            lines.add(view.summary(RENDERER));
        }
        return String.join("; ", lines);
    }

    /** Whether any peer's in-flight edit in a project collides with this user's pending edits. */
    public boolean collidesIn(String projectId) {
        for (SpeculativeView view : manager.viewsIn(projectId)) {
            if (view.collides()) {
                return true;
            }
        }
        return false;
    }

    /** The full view of one peer's in-flight edit, for a surface that wants the operations or the rebased state. */
    public SpeculativeView viewOf(String projectId, String origin) {
        return manager.viewOf(projectId, origin);
    }

    /** Subscribe to preview changes (a UI refresh callback). The handle unsubscribes on close. */
    public AutoCloseable addListener(Runnable onChange) {
        return manager.addListener(onChange);
    }

    /** The same renderer the commit/update/merge/history trees use, so one change reads the same everywhere. */
    private static final OperationRenderer RENDERER = OperationRenderer.basic();

    // --- the workbench world the manager reconciles against ---

    /**
     * The current speculation world.
     *
     * <p>The mapping from {@link ProjectSpaceView} to the manager's narrow {@code Editable} is the whole adapter: a
     * project id and the already-open {@link com.humanfactor.emf.repository.client.ProjectSpace}, or {@code null} if
     * the host has not opened it. {@code openedSpace()} never opens one — a preview feature must not cause a
     * snapshot read.
     */
    private SpeculationManager.World world() {
        RepositorySession session = context.repositorySession();
        WorkspaceView workspace = context.workspaceView();
        boolean loaded = workspace != null && workspace.isLoaded();
        List<SpeculationManager.Editable> projects = new ArrayList<>();
        if (loaded) {
            for (ProjectSpaceView node : workspace.projects()) {
                if (node.state() == ProjectState.LOCAL) {
                    continue; // on no server — nobody to preview with
                }
                projects.add(new SpeculationManager.Editable(
                        node.projectId(), node.openedSpace().orElse(null)));
            }
        }
        return new SpeculationManager.World(
                session == null ? null : session.client(), loaded, List.copyOf(projects),
                VellumPreferences.isSpeculationEnabled(), me());
    }

    private String me() {
        return context.clientSession() == null ? null : context.clientSession().username().orElse(null);
    }
}
