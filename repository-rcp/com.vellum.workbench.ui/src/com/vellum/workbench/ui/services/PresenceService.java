package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceListener;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceCursor;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceLocation;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceManager;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRollup;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.eclipse.swt.widgets.Display;

/**
 * The workbench binding of the SDK's presence (ADR&nbsp;0011 phase 2; presence-websocket-channel design note) — the
 * "also here: ana, bob" awareness the Model Explorer paints on a project row. The orchestration — the presence
 * WebSocket per checked-out project, the feature-probe, the registry, per-element locations — lives in the kit's
 * {@link PresenceManager}; this class is the thin adapter that feeds it the workbench world (from the
 * {@link WorkbenchContext} + preferences) and follows the session and workspace, calling {@link PresenceManager#resync()}
 * on every change. The Model Explorer subscribes via {@link #addListener} and reads {@link #peersIn}/{@link #peersAt}.
 */
public final class PresenceService implements com.vellum.workbench.ui.providers.PresenceDecorator.View {

    /**
     * Who else is in one project, and within which of its structure nodes: what the Model Explorer's decorator reads.
     * Immutable, so the decoration thread may read it while the UI thread builds the next.
     *
     * @param peers  everyone else present in the project, sorted
     * @param within for each structure node, who is at it or at anything it holds
     */
    public record ProjectPresence(List<String> peers, Map<ModelElementId, List<String>> within) {

        public ProjectPresence {
            peers = List.copyOf(peers);
            within = Map.copyOf(within);
        }

        /** Who is within {@code node}; empty for nobody. */
        public List<String> within(ModelElementId node) {
            return within.getOrDefault(node, List.of());
        }
    }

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
    private final WorkspaceListener workspaceListener = event -> {
        onChanged();
        queueRefresh(); // an edit can move what lies within what
    };
    private boolean started;
    private AutoCloseable presenceSubscription;

    // The rollup's inputs and output. The policy says what a model's elements contain, and only the EMF layer knows
    // it (MetamodelStartup installs it); without it a model is flat and only its root reaches the model's row.
    private volatile Supplier<ContainmentPolicy> containment = ContainmentPolicy::defaults;
    private volatile Map<String, ProjectPresence> snapshot = Map.of();
    private final Map<String, Map<String, Presence>> simulated = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile List<Collaborators.InProject> collaborators = List.of();
    private final List<Runnable> refreshed = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final Map<String, Indexed> rollups = new HashMap<>(); // UI thread only
    private final AtomicBoolean refreshQueued = new AtomicBoolean();

    /** A project's rollup, kept until the project changes shape. */
    private record Indexed(Project project, long structuralVersion, PresenceRollup rollup) {
    }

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
        presenceSubscription = manager.addListener(this::queueRefresh);
    }

    /** Close every channel and detach the listeners. Idempotent. Called from {@code preShutdown}. */
    public synchronized void shutdown() {
        started = false;
        context.removeSessionListener(sessionListener);
        WorkspaceView workspace = context.workspaceView();
        if (workspace != null) {
            workspace.removeListener(workspaceListener);
        }
        if (presenceSubscription != null) {
            try {
                presenceSubscription.close();
            } catch (Exception ignored) {
                // a listener-set removal
            }
            presenceSubscription = null;
        }
        manager.close();
    }

    /** Installs what a model's elements contain, for rolling a peer up to the model they are in (the EMF layer's). */
    public void useContainment(Supplier<ContainmentPolicy> policy) {
        this.containment = Objects.requireNonNull(policy, "policy");
        queueRefresh();
    }

    /** What the rollup currently takes a model's elements to contain. */
    public ContainmentPolicy containment() {
        return containment.get();
    }

    @Override
    public ProjectPresence presenceIn(String projectId) {
        return snapshot.get(projectId);
    }

    @Override
    public boolean isUnavailable() {
        return manager.isUnavailable();
    }

    /**
     * Rebuilds the snapshot on the UI thread, once however many changes arrive before it runs. Presence changes arrive
     * on the WebSocket's thread, and the rollup reads projects, which a live model confines to the UI thread.
     */
    private void queueRefresh() {
        if (!refreshQueued.compareAndSet(false, true)) {
            return;
        }
        Display display = Display.getDefault();
        if (display == null || display.isDisposed()) {
            refreshQueued.set(false);
            return;
        }
        display.asyncExec(() -> {
            refreshQueued.set(false);
            refresh();
        });
    }

    /** Recomputes who is within what, for every server project someone else is in. On the UI thread. */
    void refresh() {
        WorkspaceView workspace = context.workspaceView();
        Map<String, ProjectPresence> next = new HashMap<>();
        List<Collaborators.InProject> people = new java.util.ArrayList<>();
        if (workspace != null && workspace.isLoaded()) {
            for (ProjectSpaceView view : workspace.projects()) {
                if (view.state() == ProjectState.LOCAL) {
                    continue;
                }
                List<Presence> others = othersIn(view.projectId());
                if (others.isEmpty()) {
                    continue;
                }
                List<String> peers = others.stream().map(Presence::username).sorted().toList();
                Map<ModelElementId, List<String>> within = Map.of();
                ProjectSpace space = view.openedSpace().orElse(null); // never opened just to decorate it
                PresenceRollup rollup = null;
                if (space != null) {
                    rollup = rollupOf(view.projectId(), space.project());
                    within = rollup.peersWithin(others);
                }
                next.put(view.projectId(), new ProjectPresence(peers, within));
                people.add(new Collaborators.InProject(view.projectId(), view.localName(),
                        Collaborators.of(others, space == null ? null : space.project(), rollup,
                                node -> view.directory().pathOf(node)))); // open already, so directory() opens nothing
            }
        }
        rollups.keySet().retainAll(next.keySet());
        snapshot = Map.copyOf(next);
        people.sort(java.util.Comparator.comparing(Collaborators.InProject::projectName));
        collaborators = List.copyOf(people);
        com.vellum.workbench.ui.providers.PresenceDecorator.refresh();
        for (Runnable listener : refreshed) {
            listener.run();
        }
    }

    /**
     * The Commit or Update dialog's hint for {@code changes} in {@code view}: who else is working right now where
     * they land, or {@code null}. Asks the manager afresh rather than the snapshot, since a dialog is about to be
     * decided on. Never opens a project for it. On the UI thread, because the rollup reads the project.
     */
    public String hintFor(ProjectSpaceView view, List<com.humanfactor.emf.repository.operation.AbstractOperation> changes,
                          PresenceHints.Direction direction) {
        if (view == null || !view.state().isOnServer()) {
            return null;
        }
        List<Presence> others = othersIn(view.projectId());
        ProjectSpace space = view.openedSpace().orElse(null);
        if (others.isEmpty() || space == null) {
            return null;
        }
        return PresenceHints.of(direction, changes, others, rollupOf(view.projectId(), space.project()),
                node -> view.directory().pathOf(node));
    }

    /** The other users present in {@code projectId}, one per user, each with where they are; empty for nobody. */
    public List<Presence> othersIn(String projectId) {
        Map<String, Presence> simulatedHere = simulated.get(projectId);
        if (simulatedHere == null || simulatedHere.isEmpty()) {
            return manager.othersIn(projectId);
        }
        Map<String, Presence> merged = new java.util.LinkedHashMap<>();
        for (Presence real : manager.othersIn(projectId)) {
            merged.put(real.username(), real);
        }
        merged.putAll(simulatedHere); // one location per user: a simulated one stands in for the real one
        return List.copyOf(merged.values());
    }

    /**
     * <b>Presence for a test or a demo, without a server.</b> Until the returned handle is closed, {@code peers} are
     * present in {@code projectId} as far as everything in the workbench can tell: the Model Explorer's decorations,
     * the Collaborators view, the Commit and Update hints, and the editors' trees all read them exactly as they read
     * peers a server reports, through {@link #othersIn}. One location per user: a simulated user stands in for a real
     * one of the same name. Closing the handle takes away exactly what it added.
     *
     * <p><b>Nothing simulated leaves this process.</b> The local user's own announcements are untouched, and no frame
     * carries a simulated peer, so a server and every other client see nothing.
     *
     * <p><b>Why here.</b> Every one of those surfaces reads presence through this service, and the manager below it
     * learns peers only from a WebSocket. Simulating at the manager would mean a fake transport and a connected
     * session, which is the whole of presence's machinery for a test that is about what the workbench shows. So the
     * seam is the one place they all read from, and a test of any of them can drive the real refresh, rollup and
     * painting behind it.
     */
    public AutoCloseable simulate(String projectId, List<Presence> peers) {
        Objects.requireNonNull(projectId, "projectId");
        Map<String, Presence> added = new java.util.LinkedHashMap<>();
        for (Presence peer : peers) {
            added.put(peer.username(), peer);
        }
        simulated.compute(projectId, (id, current) -> {
            Map<String, Presence> next = current == null ? new java.util.LinkedHashMap<>()
                    : new java.util.LinkedHashMap<>(current);
            next.putAll(added);
            return Map.copyOf(next);
        });
        queueRefresh();
        return () -> {
            simulated.computeIfPresent(projectId, (id, current) -> {
                Map<String, Presence> next = new java.util.LinkedHashMap<>(current);
                added.forEach((user, peer) -> next.remove(user, peer));
                return next.isEmpty() ? null : Map.copyOf(next);
            });
            queueRefresh();
        };
    }

    /** Who else is in each server project and where, as of the last refresh; read on any thread. */
    public List<Collaborators.InProject> collaborators() {
        return collaborators;
    }

    /**
     * Runs {@code onRefreshed} on the UI thread after each refresh of what presence shows. For the Collaborators view,
     * which must redraw from the same snapshot the decorator reads. The handle unsubscribes on close.
     */
    public AutoCloseable addRefreshListener(Runnable onRefreshed) {
        refreshed.add(onRefreshed);
        return () -> refreshed.remove(onRefreshed);
    }

    private PresenceRollup rollupOf(String projectId, Project project) {
        Indexed indexed = rollups.get(projectId);
        if (indexed == null || indexed.project() != project
                || indexed.structuralVersion() != project.structuralVersion()) {
            indexed = new Indexed(project, project.structuralVersion(),
                    PresenceRollup.of(project, containment.get()));
            rollups.put(projectId, indexed);
        }
        return indexed.rollup();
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
