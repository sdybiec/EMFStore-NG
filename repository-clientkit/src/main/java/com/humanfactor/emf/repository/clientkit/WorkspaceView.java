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

    // --- lifecycle ---

    /**
     * Load the workspace registry and (re)populate the project nodes (drill-down §8). Project spaces are not
     * opened here — each {@link ProjectSpaceView} materializes on first use. Fires {@link WorkspaceEvent#loaded()}.
     */
    public void restore() {
        workspace = locator.locate();
        projects.clear();
        for (ProjectSpaceHandle handle : workspace.projectSpaces()) {
            projects.add(new ProjectSpaceView(handle, ProjectState.forHandle(handle), locator));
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
        projects.removeIf(p -> p.localName().equals(handle.localName()));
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
                old.projectId(), old.localName(), origin, root, old.stateDir(), old.directoryPath());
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
        return createLocal(projectId, localName, base, "");
    }

    /**
     * As {@link #createLocal(String, String, Project)} but placing the new project in a workspace {@code directoryPath}
     * (see {@link #createDirectory}); {@code ""} is the workspace root. The target directory (and any missing ancestors)
     * is created if it does not exist, so a "New Model in this folder" action is one call.
     */
    public ProjectSpaceView createLocal(String projectId, String localName, Project base, String directoryPath) {
        requireLoaded();
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(localName, "localName");
        Objects.requireNonNull(base, "base");
        String dir = normalizePath(directoryPath);
        registerDirectory(dir); // ensure the target folder (and ancestors) exist before placing a project in it
        Path stateDir = locator.projectDir(projectId);
        VersionId localBase = VersionId.of("0");     // never shared → no server version yet
        ProjectSpace space = new ProjectSpace(projectId, base, localBase);
        ProjectSpaceHandle handle = new ProjectSpaceHandle(projectId, localName, null, localBase, stateDir, dir);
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
                old.projectId(), old.localName(), null, localBase, old.stateDir(), old.directoryPath()); // ⇒ LOCAL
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
        Path stateDir = locator.projectDir(projectId);
        ProjectSpace space = new ProjectSpace(projectId, base, version);
        ProjectSpaceHandle handle = new ProjectSpaceHandle(projectId, localName, origin, version, stateDir);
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
        locator.deleteProject(node.projectId()); // best-effort durable cleanup
        fire(WorkspaceEvent.removed(node));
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
                old.projectId(), newLocalName, old.origin(), old.baseVersion(), old.stateDir(), old.directoryPath());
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

    // --- workspace directories (the folder tree the Model Explorer groups projects under) --------------------------

    /** The registered workspace-directory paths (normalized, "/"-separated), sorted; the root {@code ""} is implicit. */
    public List<String> directories() {
        requireLoaded();
        return workspace.directories().stream().sorted().toList();
    }

    /** The immediate child directories of {@code path} (its subfolders), sorted. {@code ""} lists the top-level folders. */
    public List<String> childDirectories(String path) {
        requireLoaded();
        String parent = normalizePath(path);
        return workspace.directories().stream().filter(d -> parent.equals(parentOf(d))).sorted().toList();
    }

    /** The projects whose workspace directory is exactly {@code path} (not its subfolders), in registry order. */
    public List<ProjectSpaceView> projectsIn(String path) {
        String dir = normalizePath(path);
        return projects.stream().filter(p -> p.directoryPath().equals(dir)).toList();
    }

    /** Whether {@code path} is a registered workspace directory. */
    public boolean directoryExists(String path) {
        return workspace != null && workspace.directories().contains(normalizePath(path));
    }

    /** Create a workspace directory (and any missing ancestors); idempotent. Fires directories-changed. */
    public void createDirectory(String path) {
        requireLoaded();
        String dir = normalizePath(path);
        if (dir.isEmpty()) {
            throw new IllegalArgumentException("cannot create the workspace root");
        }
        if (workspace.directories().contains(dir)) {
            return; // already exists — idempotent
        }
        registerDirectory(dir);
        persist();
        fire(WorkspaceEvent.directoriesChanged(null));
    }

    /**
     * Move a project into a workspace {@code destDirectory} ({@code ""} = root); the destination (and any missing
     * ancestors) is created if absent. Keeps the project's live space, so an open editor is undisturbed. Returns the
     * moved node and fires directories-changed.
     */
    public ProjectSpaceView moveProject(ProjectSpaceView node, String destDirectory) {
        requireLoaded();
        Objects.requireNonNull(node, "node");
        String dest = normalizePath(destDirectory);
        registerDirectory(dest);
        ProjectSpaceView moved = replaceHandleDirectory(node, dest);
        persist();
        fire(WorkspaceEvent.directoriesChanged(moved));
        return moved;
    }

    /** Rename a directory's last segment in place; re-parents every descendant folder and project. Fires the event. */
    public void renameDirectory(String path, String newName) {
        requireLoaded();
        String dir = requireExistingDirectory(path);
        String target = join(parentOf(dir), requireSegment(newName));
        if (target.equals(dir)) {
            return;
        }
        requireFreeDirectory(target);
        rekeyPrefix(dir, target);
        persist();
        fire(WorkspaceEvent.directoriesChanged(null));
    }

    /** Move a directory (and its whole subtree) under {@code newParent} ({@code ""} = root). Rejects self/descendant. */
    public void moveDirectory(String path, String newParent) {
        requireLoaded();
        String dir = requireExistingDirectory(path);
        String parent = normalizePath(newParent);
        if (parent.equals(dir) || isUnder(dir, parent)) {
            throw new IllegalArgumentException("cannot move a directory into itself or one of its subfolders");
        }
        String target = join(parent, lastSegment(dir));
        if (target.equals(dir)) {
            return; // already there
        }
        requireFreeDirectory(target);
        registerDirectory(parent); // the destination parent must exist
        rekeyPrefix(dir, target);
        persist();
        fire(WorkspaceEvent.directoriesChanged(null));
    }

    /**
     * Delete a workspace directory. {@code recursive == false} requires it to be empty (no subfolders and no projects
     * anywhere beneath) or throws {@link IllegalStateException}. {@code recursive == true} removes the whole folder
     * subtree and moves every project beneath it up to the deleted directory's parent — the models are kept, only the
     * grouping is dropped. Fires directories-changed.
     */
    public void deleteDirectory(String path, boolean recursive) {
        requireLoaded();
        String dir = requireExistingDirectory(path);
        List<ProjectSpaceView> contained = projects.stream()
                .filter(p -> isUnderOrEqual(dir, p.directoryPath())).toList();
        boolean hasSubdirs = workspace.directories().stream().anyMatch(d -> isUnder(dir, d));
        if (!recursive && (hasSubdirs || !contained.isEmpty())) {
            throw new IllegalStateException("directory '" + dir + "' is not empty");
        }
        String parent = parentOf(dir);
        for (ProjectSpaceView node : contained) {
            replaceHandleDirectory(node, parent); // preserve the model — re-root it under the deleted dir's parent
        }
        for (String d : new ArrayList<>(workspace.directories())) {
            if (isUnderOrEqual(dir, d)) {
                workspace.removeDirectory(d);
            }
        }
        persist();
        fire(WorkspaceEvent.directoriesChanged(null));
    }

    // --- directory helpers (path model: "/"-separated, root == "") ---

    /** Swap a node's handle onto {@code newDir}, replacing it in the registry and node list; returns the new node. */
    private ProjectSpaceView replaceHandleDirectory(ProjectSpaceView node, String newDir) {
        ProjectSpaceHandle moved = node.handle().withDirectory(newDir);
        workspace.removeHandle(moved.localName());
        workspace.addHandle(moved);
        ProjectSpaceView movedNode = node.rehandle(moved, node.state()); // keep the live space (open editors survive)
        projects.replaceAll(p -> p == node ? movedNode : p);
        return movedNode;
    }

    /** Re-key every registered directory and project under {@code oldPrefix} to sit under {@code newPrefix}. */
    private void rekeyPrefix(String oldPrefix, String newPrefix) {
        for (String d : new ArrayList<>(workspace.directories())) {
            if (isUnderOrEqual(oldPrefix, d)) {
                workspace.removeDirectory(d);
                workspace.addDirectory(newPrefix + d.substring(oldPrefix.length()));
            }
        }
        for (ProjectSpaceView node : projects.stream().filter(p -> isUnderOrEqual(oldPrefix, p.directoryPath())).toList()) {
            replaceHandleDirectory(node, newPrefix + node.directoryPath().substring(oldPrefix.length()));
        }
    }

    /** Register {@code dir} and every ancestor as a workspace directory (no persist/fire; callers do that). */
    private void registerDirectory(String dir) {
        for (String d = dir; !d.isEmpty(); d = parentOf(d)) {
            workspace.addDirectory(d);
        }
    }

    private String requireExistingDirectory(String path) {
        String dir = normalizePath(path);
        if (dir.isEmpty()) {
            throw new IllegalArgumentException("the workspace root is not a directory");
        }
        if (!workspace.directories().contains(dir)) {
            throw new IllegalArgumentException("no such workspace directory: '" + dir + "'");
        }
        return dir;
    }

    private void requireFreeDirectory(String target) {
        if (workspace.directories().contains(target)) {
            throw new IllegalArgumentException("a directory named '" + target + "' already exists");
        }
    }

    private static String requireSegment(String name) {
        String segment = name == null ? "" : name.trim();
        if (segment.isEmpty() || segment.contains("/")) {
            throw new IllegalArgumentException("a folder name is required and may not contain '/'");
        }
        return segment;
    }

    /** Normalize a "/"-separated path: trim segments, drop blanks and {@code .}/{@code ..}; the root is {@code ""}. */
    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String raw : path.split("/")) {
            String segment = raw.trim();
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                continue; // no relative navigation in a workspace path
            }
            if (out.length() > 0) {
                out.append('/');
            }
            out.append(segment);
        }
        return out.toString();
    }

    private static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static String lastSegment(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private static String join(String parent, String name) {
        return parent.isEmpty() ? name : parent + "/" + name;
    }

    /** {@code path} is strictly below {@code ancestor} (a descendant folder). */
    private static boolean isUnder(String ancestor, String path) {
        return ancestor.isEmpty() ? !path.isEmpty() : path.startsWith(ancestor + "/");
    }

    private static boolean isUnderOrEqual(String ancestor, String path) {
        return path.equals(ancestor) || isUnder(ancestor, path);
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
