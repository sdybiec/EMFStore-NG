package com.humanfactor.emf.repository.clientkit;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ProjectProjection;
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
 * {@link ProjectSpaceView}s with lifecycle {@link ProjectState} and change events. It adds no on-disk format;
 * persistence is delegated to the SDK's {@link WorkspaceLocator}/{@code WorkspaceStore}, rooted at the Eclipse
 * instance area.
 *
 * <p>Lifecycle: {@link #restore()} at startup loads the registry and populates the nodes (project spaces stay
 * closed until first use); {@link #persist()} at shutdown flushes the registry. This class holds no SWT and is
 * fully headless-testable.
 */
public final class WorkspaceView {

    private final WorkspaceLocator locator;
    private final List<WorkspaceListener> listeners = new CopyOnWriteArrayList<>();
    private final List<ProjectSpaceView> projects = new ArrayList<>();

    private Workspace workspace; // the SDK registry — authoritative; null until restore()

    public WorkspaceView(WorkspaceLocator locator) {
        this.locator = Objects.requireNonNull(locator, "locator");
    }

    /** Build a model rooted at a managed store under {@code root} (the Eclipse instance area — drill-down §8). */
    public static WorkspaceView atRoot(Path root) {
        return new WorkspaceView(WorkspaceLocator.atRoot(root));
    }

    /**
     * Sets what project spaces opened from now on hold, for a host that keeps a space's state in a form of its own
     * (a live EMF model); see {@link ProjectProjection}. Spaces already open are not affected.
     */
    public void useProjection(ProjectProjection projection) {
        locator.useProjection(projection);
    }

    // --- lifecycle ---

    /**
     * Load the workspace registry and (re)populate the project nodes (drill-down §8). Project spaces are not
     * opened here — each {@link ProjectSpaceView} materializes on first use. Fires {@link WorkspaceEvent#loaded()}.
     *
     * <p>Any nodes already present are {@linkplain #dropNodes closed} before being discarded — a re-restore over a
     * live workspace otherwise leaves every open space behind with its pending-log handle still held.
     */
    public void restore() {
        workspace = locator.locate();
        dropNodes(p -> true);
        for (ProjectSpaceHandle handle : workspace.projectSpaces()) {
            projects.add(new ProjectSpaceView(handle, ProjectState.forHandle(handle), locator));
        }
        fire(WorkspaceEvent.loaded());
    }

    /**
     * Removes the matching nodes from this model, closing each one on its way out.
     *
     * <h2>Why the close is not optional</h2>
     * Dropping a node's reference does not drop its {@link com.humanfactor.emf.repository.client.ProjectSpace}. A
     * node that has been opened holds a materialized space with the project's {@code pending.log} handle open, and a
     * dropped-but-unclosed node keeps holding it — which leaves the file locked (notably on Windows, defeating a
     * later delete or re-materialize) and, worse, leaves a <em>second</em> open space over the same slot as soon as
     * the replacement node materializes its own. Two open spaces over one log each see only their own in-memory
     * pending list while both append to the same file, so whichever one an editor happens to be holding disagrees
     * with the one Commit reads, and neither is obviously wrong.
     *
     * <p>Closing on the way out makes the discarded space read-only, so an editor still holding it now fails loudly
     * on the next edit instead of recording into a fork. {@link #promoteInPlace} deliberately does not come through
     * here: a Share keeps the same node and the same live space precisely so an open editor's edits survive it.
     */
    private void dropNodes(java.util.function.Predicate<ProjectSpaceView> matching) {
        for (ProjectSpaceView dropped : List.copyOf(projects)) {
            if (matching.test(dropped)) {
                dropped.close();
            }
        }
        projects.removeIf(matching);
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
    public List<ProjectSpaceView> projects() {
        return List.copyOf(projects);
    }

    /** The registered servers (immutable view). Empty before {@link #restore()}. */
    public List<ServerInfo> servers() {
        return workspace == null ? List.of() : workspace.servers();
    }

    public Optional<ProjectSpaceView> project(String localName) {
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
    public ProjectSpaceView addProject(ProjectSpaceHandle handle, ProjectState state) {
        requireLoaded();
        workspace.addHandle(handle);
        dropNodes(p -> p.localName().equals(handle.localName())); // an upsert replaces the node: close what it drops
        ProjectSpaceView node = new ProjectSpaceView(handle, state, locator);
        projects.add(node);
        fire(WorkspaceEvent.added(node));
        return node;
    }

    /**
     * Materialize a server checkout into the workspace as a durable, checked-out {@link ProjectSpaceView} (M4; drill-down
     * {@code vellum-rcp-share-checkout.md} §7.3) — the recipe the SDK's own {@code WorkspaceSdk.checkout} uses.
     * Checkpoints the {@code result}'s project into the managed store under {@code projectId} (so it survives a
     * restart and reopens on demand), registers the handle as {@link ProjectState#CHECKED_OUT}, flushes the
     * registry, and fires {@link WorkspaceEvent#added} so the Model Explorer shows it. Re-checking-out the same
     * {@code localName} (e.g. switching branch) replaces the prior node. The caller performs the transport
     * {@code checkout} and passes the {@link CheckoutResult}, so this stays free of the transport client.
     */
    public ProjectSpaceView checkout(String projectId, String localName, CheckoutResult result, ServerRef origin) {
        Objects.requireNonNull(result, "result");
        return register(projectId, localName, result.project(), result.version(), origin, ProjectState.CHECKED_OUT);
    }

    /**
     * Promote a project to a server as a durable, shared {@link ProjectSpaceView} (M4 Share; drill-down
     * {@code vellum-rcp-share-checkout.md} §4) — the recipe the SDK's own {@code WorkspaceSdk.share} uses. The caller
     * performs the transport {@code share} (which mints {@code root} = v0 and makes the sharer the project ADMIN) and
     * passes the shared {@code base} project and {@code root} version.
     *
     * <p>When the project is already in the workspace as a {@link ProjectState#LOCAL} node — the common path
     * (create/import, then Share) — it is promoted <b>in place</b> ({@link #promoteInPlace}): the same node and its
     * live {@link ProjectSpace} are kept and only the server lineage (origin + base version) advances, so an editor
     * open across the Share keeps recording into the very same space and its edits stay visible to Commit. That fires
     * {@link WorkspaceEvent#stateChanged}. Otherwise (a direct Share of content not yet in the workspace) a fresh
     * {@link ProjectState#SHARED} node is checkpointed against {@code origin} and {@link WorkspaceEvent#added} fires.
     * Stays free of the transport client.
     */
    public ProjectSpaceView share(String projectId, String localName, Project base, VersionId root, ServerRef origin) {
        requireLoaded();
        Objects.requireNonNull(origin, "origin");
        // A Share promotes a project that is already in the workspace as a LOCAL node (the common path: create/import
        // then Share). Transition that node IN PLACE — same node identity, same live ProjectSpace — instead of
        // discarding it for a fresh one. An editor open across the Share keeps recording into the very same space, so
        // its edits stay visible to a subsequent Commit; replacing the space here would strand them ("nothing to
        // commit"). Only when there is no such local node (a direct Share of content not yet in the workspace) do we
        // register a fresh node from {@code base}.
        return projects.stream()
                .filter(p -> p.state() == ProjectState.LOCAL
                        && p.localName().equals(localName) && p.projectId().equals(projectId))
                .findFirst()
                .map(local -> promoteInPlace(local, root, origin))
                .orElseGet(() -> register(projectId, localName, base, root, origin, ProjectState.SHARED));
    }

    /**
     * Promote an existing {@link ProjectState#LOCAL} node to {@link ProjectState#SHARED} without replacing its live
     * {@link ProjectSpace}. The project's current content (base + any local edits) becomes the shared root version, so
     * the pending edits are baked into the base and cleared, the base version advances to {@code root}, and the
     * durable snapshot is rewritten to match — leaving the space reading "at {@code root} with nothing pending". The
     * node is rehandled onto the origin-bearing handle (adopting the same space; see {@link ProjectSpaceView#rehandle}) and
     * the registry is flushed, so the promotion survives a restart. Fires {@link WorkspaceEvent#stateChanged}.
     */
    private ProjectSpaceView promoteInPlace(ProjectSpaceView local, VersionId root, ServerRef origin) {
        ProjectSpace space = local.open();       // the live local space — editors record into this very instance
        space.clearPending();                    // the shared content is now the base at v0: no pending relative to it
        space.setBaseVersion(root);              // writes the durable header through
        ProjectSpaceHandle old = local.handle();
        ProjectSpaceHandle shared = new ProjectSpaceHandle(
                old.projectId(), old.localName(), origin, root, old.stateKey());
        locator.snapshot(shared, space);         // rewrite state.snap = current content (pending now empty)
        workspace.removeHandle(old.localName());
        workspace.addHandle(shared);
        ProjectSpaceView sharedNode = local.rehandle(shared, ProjectState.SHARED);
        projects.replaceAll(p -> p == local ? sharedNode : p);
        persist();
        fire(WorkspaceEvent.stateChanged(sharedNode));
        return sharedNode;
    }

    /**
     * Create a durable {@link ProjectState#LOCAL} project in the workspace from an already-materialized {@code base}
     * project (M4/M2 onboarding; drill-down {@code vellum-rcp-share-checkout.md} §4) — e.g. an EMF model mapped to a
     * {@code Project}. It has no origin server and no server version (a placeholder base until {@link #share}
     * promotes it to v0), is checkpointed so it survives a restart, and fires {@link WorkspaceEvent#added} so the
     * Model Explorer shows it. This is the source a {@link #share} then acts on.
     */
    public ProjectSpaceView createLocal(String projectId, String localName, Project base) {
        requireLoaded();
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(localName, "localName");
        Objects.requireNonNull(base, "base");
        String stateKey = locator.projectSlot(projectId, localName);
        VersionId localBase = VersionId.of("0");     // never shared → no server version yet
        ProjectSpace space = new ProjectSpace(projectId, base, localBase);
        ProjectSpaceHandle handle = new ProjectSpaceHandle(projectId, localName, null, localBase, stateKey);
        locator.checkpoint(handle, space);           // durable state (header + snapshot)
        space.close();                               // release the pending-log handle: the node reopens its own lazily
        ProjectSpaceView node = addProject(handle, ProjectState.LOCAL); // origin == null ⇒ LOCAL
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
     * node (a fresh {@link ProjectSpaceView} over the local handle).
     */
    public ProjectSpaceView makeLocal(ProjectSpaceView node) {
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
                old.projectId(), old.localName(), null, localBase, old.stateKey()); // origin == null ⇒ LOCAL
        workspace.removeHandle(old.localName());
        workspace.addHandle(demoted);
        // Adopt the live space (node.open() above materialized it) so an editor open across the demotion keeps
        // recording into the same space rather than being orphaned onto a freshly reopened one.
        ProjectSpaceView localNode = node.rehandle(demoted, ProjectState.LOCAL);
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
    private ProjectSpaceView register(String projectId, String localName, Project base, VersionId version,
                                 ServerRef origin, ProjectState state) {
        requireLoaded();
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(localName, "localName");
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(origin, "origin");
        String stateKey = locator.projectSlot(projectId, localName);
        ProjectSpace space = new ProjectSpace(projectId, base, version);
        ProjectSpaceHandle handle = new ProjectSpaceHandle(projectId, localName, origin, version, stateKey);
        locator.checkpoint(handle, space);           // durable state (header + snapshot)
        space.close();                               // release the pending-log handle: the node reopens its own lazily
        ProjectSpaceView node = addProject(handle, state); // registers handle + node, fires added
        persist();                                    // flush the workspace registry
        return node;
    }

    /**
     * Remove a project from the <b>local workspace</b>: drop its registry handle, delete its durable state from the
     * managed store, and forget the node. This is local-only — a {@link ProjectState#SHARED}/{@link
     * ProjectState#CHECKED_OUT} project's copy on its server is untouched (re-check-out to get it back). The registry
     * drop is flushed durably before the (best-effort) state deletion, so the removal survives a restart even if a
     * locked file leaves orphan bytes behind. The node's open project space is {@linkplain ProjectSpaceView#close closed}
     * first so its durable pending-log handle is released — otherwise that handle keeps {@code pending.log} locked
     * (notably on Windows), which both defeats the delete and blocks re-creating a project in the same directory.
     * Fires {@link WorkspaceEvent#removed}.
     */
    public void remove(ProjectSpaceView node) {
        requireLoaded();
        Objects.requireNonNull(node, "node");
        workspace.removeHandle(node.localName());
        projects.removeIf(p -> p.localName().equals(node.localName()));
        persist();                              // registry no longer references it — authoritative
        node.close();                           // drop the open pending-log handle so the file is unlocked for delete
        locator.deleteProject(node.handle().stateKey()); // best-effort cleanup, addressed by slot not by id
        fire(WorkspaceEvent.removed(node));
    }

    /**
     * Forget <b>every</b> checked-out project (ADR 0016 FO-2): {@link #remove} each, dropping its handle and durable
     * state. Servers stay registered; use {@link #reset()} for a full factory reset. Idempotent on an empty workspace.
     */
    public void forgetAll() {
        requireLoaded();
        for (ProjectSpaceView node : List.copyOf(projects)) {
            remove(node);
        }
    }

    /**
     * Factory-reset the workspace (ADR 0016 FO-2): {@link #forgetAll} every project, then drop every registered server,
     * and flush the emptied registry. The whole-workspace counterpart to per-project {@link #remove}; the desktop
     * mirror of the web kit's {@code WorkspaceStore.reset()} / {@code resetWorkspaces()}.
     */
    public void reset() {
        forgetAll();
        for (ServerInfo server : List.copyOf(workspace.servers())) {
            workspace.removeServer(server.id());
        }
        persist();
    }

    /**
     * Per-project local-storage accounting (ADR 0016 FO-1): each project's name, id, state, whether it is open, and its
     * pending-operation count. A <b>peek</b> — a closed project is not materialized, so it reports 0 pending (open it,
     * or call through {@code WorkspaceAdmin}, for a live count). Combined with the attachment-cache footprint in
     * {@code WorkspaceStorageReport}.
     */
    public List<WorkspaceUsage> usage() {
        requireLoaded();
        return projects.stream()
                .map(v -> new WorkspaceUsage(v.localName(), v.projectId(), v.state(), v.isOpen(),
                        v.openedSpace().map(ps -> ps.pendingOperations().size()).orElse(0)))
                .toList();
    }

    /**
     * Rename a project's <b>local (workspace) name</b> — the label the Model Explorer shows. Its server identity
     * ({@code projectId}) and durable state directory are unchanged, so a shared/checked-out project keeps the same
     * project on its server; this only relabels the local copy. Rejects a name already used by another project.
     * Swaps the registry handle, flushes the registry, and fires {@link WorkspaceEvent#renamed}. Returns the renamed
     * node (a fresh {@link ProjectSpaceView} over the new handle).
     */
    public ProjectSpaceView rename(ProjectSpaceView node, String newLocalName) {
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
                old.projectId(), newLocalName, old.origin(), old.baseVersion(), old.stateKey());
        workspace.removeHandle(old.localName());
        workspace.addHandle(renamed);
        ProjectSpaceView renamedNode = new ProjectSpaceView(renamed, node.state(), locator);
        projects.replaceAll(p -> p == node ? renamedNode : p);
        persist();
        fire(WorkspaceEvent.renamed(renamedNode));
        return renamedNode;
    }

    /** Transition a project's lifecycle state (e.g. Share promotes LOCAL → SHARED). Fires state-changed. */
    public void setState(ProjectSpaceView node, ProjectState state) {
        Objects.requireNonNull(node, "node");
        node.setState(state);
        fire(WorkspaceEvent.stateChanged(node));
    }

    /** Materialize a node's project space through the model so listeners learn of it. Fires opened. */
    public void open(ProjectSpaceView node) {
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
