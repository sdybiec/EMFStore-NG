package com.humanfactor.emf.repository.clientkit;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.Workspace;
import com.humanfactor.emf.repository.client.workspace.WorkspaceLocator;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The workbench's model of the offline workspace (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §6, §8).
 *
 * <p>A thin projection over the client SDK's {@link Workspace}: it holds the loaded {@link Workspace} as the
 * single source of truth for the registry (servers, sessions, project handles) and exposes a UI-facing view —
 * {@link ProjectNode}s with lifecycle {@link ProjectState} and change events. It adds no on-disk format;
 * persistence is delegated to the SDK's {@link WorkspaceLocator}/{@code WorkspaceStore}, rooted at the Eclipse
 * instance area.
 *
 * <p>Lifecycle: {@link #restore()} at startup loads the registry and populates the nodes (project spaces stay
 * closed until first use); {@link #persist()} at shutdown flushes the registry. This class holds no SWT and is
 * fully headless-testable.
 */
public final class WorkspaceModel {

    private final WorkspaceLocator locator;
    private final List<WorkspaceListener> listeners = new CopyOnWriteArrayList<>();
    private final List<ProjectNode> projects = new ArrayList<>();

    private Workspace workspace; // the SDK registry — authoritative; null until restore()

    public WorkspaceModel(WorkspaceLocator locator) {
        this.locator = Objects.requireNonNull(locator, "locator");
    }

    /** Build a model rooted at a managed store under {@code root} (the Eclipse instance area — drill-down §8). */
    public static WorkspaceModel atRoot(Path root) {
        return new WorkspaceModel(WorkspaceLocator.atRoot(root));
    }

    // --- lifecycle ---

    /**
     * Load the workspace registry and (re)populate the project nodes (drill-down §8). Project spaces are not
     * opened here — each {@link ProjectNode} materializes on first use. Fires {@link WorkspaceEvent#loaded()}.
     */
    public void restore() {
        workspace = locator.locate();
        projects.clear();
        for (ProjectSpaceHandle handle : workspace.projectSpaces()) {
            projects.add(new ProjectNode(handle, ProjectState.forHandle(handle), locator));
        }
        fire(WorkspaceEvent.loaded());
    }

    /** Flush the workspace registry durably (drill-down §8). No-op semantics require a prior {@link #restore()}. */
    public void persist() {
        requireLoaded();
        locator.persist(workspace);
    }

    public boolean isLoaded() {
        return workspace != null;
    }

    // --- registry accessors ---

    /** The project nodes, in registry order (immutable view). */
    public List<ProjectNode> projects() {
        return List.copyOf(projects);
    }

    /** The registered servers (immutable view). Empty before {@link #restore()}. */
    public List<ServerInfo> servers() {
        return workspace == null ? List.of() : workspace.servers();
    }

    public Optional<ProjectNode> project(String localName) {
        return projects.stream().filter(p -> p.localName().equals(localName)).findFirst();
    }

    // --- mutators (kept minimal for the foundation; share/checkout milestones extend this) ---

    /** Register a server and fire nothing structural (servers surface via {@link #servers()}). */
    public void addServer(ServerInfo server) {
        requireLoaded();
        workspace.addServer(server);
    }

    /**
     * Register a checked-out/shared project handle and surface it as a node (drill-down §6). Upserts by local
     * name, mirroring {@link Workspace#addHandle}. Fires {@link WorkspaceEvent#added}.
     */
    public ProjectNode addProject(ProjectSpaceHandle handle, ProjectState state) {
        requireLoaded();
        workspace.addHandle(handle);
        projects.removeIf(p -> p.localName().equals(handle.localName()));
        ProjectNode node = new ProjectNode(handle, state, locator);
        projects.add(node);
        fire(WorkspaceEvent.added(node));
        return node;
    }

    /**
     * Materialize a server checkout into the workspace as a durable, checked-out {@link ProjectNode} (M4; drill-down
     * {@code vellum-rcp-share-checkout.md} §7.3) — the recipe the SDK's own {@code WorkspaceSdk.checkout} uses.
     * Checkpoints the {@code result}'s project into the managed store under {@code projectId} (so it survives a
     * restart and reopens on demand), registers the handle as {@link ProjectState#CHECKED_OUT}, flushes the
     * registry, and fires {@link WorkspaceEvent#added} so the Model Explorer shows it. Re-checking-out the same
     * {@code localName} (e.g. switching branch) replaces the prior node. The caller performs the transport
     * {@code checkout} and passes the {@link CheckoutResult}, so this stays free of the transport client.
     */
    public ProjectNode checkout(String projectId, String localName, CheckoutResult result, ServerRef origin) {
        Objects.requireNonNull(result, "result");
        return register(projectId, localName, result.project(), result.version(), origin, ProjectState.CHECKED_OUT);
    }

    /**
     * Promote a project to a server as a durable, shared {@link ProjectNode} (M4 Share; drill-down
     * {@code vellum-rcp-share-checkout.md} §4) — the recipe the SDK's own {@code WorkspaceSdk.share} uses. The caller
     * performs the transport {@code share} (which mints {@code root} = v0 and makes the sharer the project ADMIN) and
     * passes the shared {@code base} project and {@code root} version; this checkpoints it against {@code origin} as
     * {@link ProjectState#SHARED} and fires {@link WorkspaceEvent#added}, replacing any prior node of the same
     * {@code localName}. Stays free of the transport client.
     */
    public ProjectNode share(String projectId, String localName, Project base, VersionId root, ServerRef origin) {
        return register(projectId, localName, base, root, origin, ProjectState.SHARED);
    }

    /**
     * Create a durable {@link ProjectState#LOCAL} project in the workspace from an already-materialized {@code base}
     * project (M4/M2 onboarding; drill-down {@code vellum-rcp-share-checkout.md} §4) — e.g. an EMF model mapped to a
     * {@code Project}. It has no origin server and no server version (a placeholder base until {@link #share}
     * promotes it to v0), is checkpointed so it survives a restart, and fires {@link WorkspaceEvent#added} so the
     * Model Explorer shows it. This is the source a {@link #share} then acts on.
     */
    public ProjectNode createLocal(String projectId, String localName, Project base) {
        requireLoaded();
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(localName, "localName");
        Objects.requireNonNull(base, "base");
        Path stateDir = locator.projectDir(projectId);
        VersionId localBase = VersionId.of("0");     // never shared → no server version yet
        ProjectSpace space = new ProjectSpace(projectId, base, localBase);
        ProjectSpaceHandle handle = new ProjectSpaceHandle(projectId, localName, null, localBase, stateDir);
        locator.checkpoint(handle, space);           // durable state (header + snapshot)
        ProjectNode node = addProject(handle, ProjectState.LOCAL); // origin == null ⇒ LOCAL
        persist();
        return node;
    }

    /**
     * Demote a shared or checked-out project back to {@link ProjectState#LOCAL} — the recovery path for when the
     * project's server copy is gone (a Reset Local Vellum wiped the server, or the origin server was decommissioned),
     * so the workbench can no longer commit or update against it. It keeps the local content — the materialized
     * snapshot and any uncommitted pending operations are untouched — but clears the server lineage: the handle loses
     * its {@code origin} and its server {@code baseVersion} resets to the local placeholder, so the project is once
     * again a never-shared LOCAL project that {@link #share} can promote to a fresh server.
     *
     * <p>Durable: the base-version reset is written through to the project's on-disk header and the demoted,
     * origin-less handle is flushed to the registry, so the demotion survives a restart. A project already
     * {@link ProjectState#LOCAL} is returned unchanged. Fires {@link WorkspaceEvent#stateChanged}. Returns the demoted
     * node (a fresh {@link ProjectNode} over the local handle).
     */
    public ProjectNode makeLocal(ProjectNode node) {
        requireLoaded();
        Objects.requireNonNull(node, "node");
        if (node.state() == ProjectState.LOCAL) {
            return node; // already workspace-only — no server lineage to clear
        }
        ProjectSpaceHandle old = node.handle();
        VersionId localBase = VersionId.of("0"); // the never-shared placeholder (mirrors createLocal)
        // Reset the durable server version on the live space (writes the header through), so a re-open recovers a
        // LOCAL base version while the snapshot and any uncommitted pending operations are preserved on disk.
        node.open().setBaseVersion(localBase);
        ProjectSpaceHandle demoted = new ProjectSpaceHandle(
                old.projectId(), old.localName(), null, localBase, old.stateDir()); // origin == null ⇒ LOCAL
        workspace.removeHandle(old.localName());
        workspace.addHandle(demoted);
        ProjectNode localNode = new ProjectNode(demoted, ProjectState.LOCAL, locator);
        projects.replaceAll(p -> p == node ? localNode : p);
        persist();                                    // flush the origin-less handle to the registry
        fire(WorkspaceEvent.stateChanged(localNode));
        return localNode;
    }

    /**
     * The shared durable-registration recipe behind {@link #checkout} and {@link #share}: checkpoint the base project
     * into the managed store under {@code projectId} (so it survives a restart and reopens on demand), register the
     * handle with {@code state}, flush the registry, and fire {@link WorkspaceEvent#added}.
     */
    private ProjectNode register(String projectId, String localName, Project base, VersionId version,
                                 ServerRef origin, ProjectState state) {
        requireLoaded();
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(localName, "localName");
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(origin, "origin");
        Path stateDir = locator.projectDir(projectId);
        ProjectSpace space = new ProjectSpace(projectId, base, version);
        ProjectSpaceHandle handle = new ProjectSpaceHandle(projectId, localName, origin, version, stateDir);
        locator.checkpoint(handle, space);           // durable state (header + snapshot)
        ProjectNode node = addProject(handle, state); // registers handle + node, fires added
        persist();                                    // flush the workspace registry
        return node;
    }

    /**
     * Remove a project from the <b>local workspace</b>: drop its registry handle, delete its durable state from the
     * managed store, and forget the node. This is local-only — a {@link ProjectState#SHARED}/{@link
     * ProjectState#CHECKED_OUT} project's copy on its server is untouched (re-check-out to get it back). The registry
     * drop is flushed durably before the (best-effort) state deletion, so the removal survives a restart even if a
     * locked file leaves orphan bytes behind. Fires {@link WorkspaceEvent#removed}.
     */
    public void remove(ProjectNode node) {
        requireLoaded();
        Objects.requireNonNull(node, "node");
        workspace.removeHandle(node.localName());
        projects.removeIf(p -> p.localName().equals(node.localName()));
        persist();                              // registry no longer references it — authoritative
        locator.deleteProject(node.projectId()); // best-effort durable cleanup
        fire(WorkspaceEvent.removed(node));
    }

    /**
     * Rename a project's <b>local (workspace) name</b> — the label the Model Explorer shows. Its server identity
     * ({@code projectId}) and durable state directory are unchanged, so a shared/checked-out project keeps the same
     * project on its server; this only relabels the local copy. Rejects a name already used by another project.
     * Swaps the registry handle, flushes the registry, and fires {@link WorkspaceEvent#renamed}. Returns the renamed
     * node (a fresh {@link ProjectNode} over the new handle).
     */
    public ProjectNode rename(ProjectNode node, String newLocalName) {
        requireLoaded();
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(newLocalName, "newLocalName");
        if (newLocalName.isBlank()) {
            throw new IllegalArgumentException("a project name is required");
        }
        if (projects.stream().anyMatch(p -> p != node && p.localName().equals(newLocalName))) {
            throw new IllegalArgumentException("a project named '" + newLocalName + "' already exists");
        }
        ProjectSpaceHandle old = node.handle();
        ProjectSpaceHandle renamed = new ProjectSpaceHandle(
                old.projectId(), newLocalName, old.origin(), old.baseVersion(), old.stateDir());
        workspace.removeHandle(old.localName());
        workspace.addHandle(renamed);
        ProjectNode renamedNode = new ProjectNode(renamed, node.state(), locator);
        projects.replaceAll(p -> p == node ? renamedNode : p);
        persist();
        fire(WorkspaceEvent.renamed(renamedNode));
        return renamedNode;
    }

    /** Transition a project's lifecycle state (e.g. Share promotes LOCAL → SHARED). Fires state-changed. */
    public void setState(ProjectNode node, ProjectState state) {
        Objects.requireNonNull(node, "node");
        node.setState(state);
        fire(WorkspaceEvent.stateChanged(node));
    }

    /** Materialize a node's project space through the model so listeners learn of it. Fires opened. */
    public void open(ProjectNode node) {
        Objects.requireNonNull(node, "node");
        boolean wasOpen = node.isOpen();
        node.open();
        if (!wasOpen) {
            fire(WorkspaceEvent.opened(node));
        }
    }

    // --- events ---

    public void addListener(WorkspaceListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeListener(WorkspaceListener listener) {
        listeners.remove(listener);
    }

    private void fire(WorkspaceEvent event) {
        for (WorkspaceListener listener : listeners) {
            listener.workspaceChanged(event);
        }
    }

    private void requireLoaded() {
        if (workspace == null) {
            throw new IllegalStateException("workspace not restored; call restore() first");
        }
    }
}
