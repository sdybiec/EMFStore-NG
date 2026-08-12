package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.nio.file.Path;
import java.util.List;

/**
 * Initializes, retrieves, and persists the workspace on the local file system (spec §4.5).
 * The only component the rest of the SDK uses to reach the managed {@link WorkspaceStore}.
 */
public final class WorkspaceLocator {

    private final WorkspaceStore store;

    public WorkspaceLocator(WorkspaceStore store) { this.store = store; }

    public static WorkspaceLocator atRoot(Path root) {
        return new WorkspaceLocator(new FilesystemWorkspaceStore(root));
    }

    /** Open the workspace registry, creating an empty one if absent (spec §5.3). */
    public Workspace locate() { return store.load(); }

    /** Flush the workspace registry (spec §5). */
    public void persist(Workspace workspace) { store.persist(workspace); }

    /** Reload the registry from disk after a crash (spec §5.3). */
    public Workspace recover() { return store.load(); }

    /** Materialize a handle offline: base snapshot + replayed pending (spec §5.3). */
    public ProjectSpace open(ProjectSpaceHandle handle) { return store.open(handle); }

    /** The per-project state directory under the managed store (spec §5.1). */
    public Path projectDir(String projectId) { return store.projectDir(projectId); }

    /** Delete a project's durable state from the managed store (spec §4.5 workspace removal). Best-effort. */
    public void deleteProject(String projectId) { store.deleteProject(projectId); }

    /** First-time checkpoint at checkout: enable durability (header + pending.log), then snapshot the base. */
    public void checkpoint(ProjectSpaceHandle handle, ProjectSpace projectSpace) {
        projectSpace.enableDurability(handle.stateDir());
        snapshot(handle, projectSpace);
    }

    /** Refresh the base-state snapshot (spec §5.2); the header/pending.log are maintained by ProjectSpace. */
    public void snapshot(ProjectSpaceHandle handle, ProjectSpace projectSpace) {
        store.writeSnapshot(handle.stateDir(), baseStateOf(projectSpace));
    }

    /**
     * Reconstructs the committed base state (at {@code baseVersion}) by unwinding the pending
     * operations from the current local state — correct whether pending is empty or was rebased by
     * a merge. state.snap must hold the base, never base+pending, so recovery replays exactly once.
     */
    private static Project baseStateOf(ProjectSpace projectSpace) {
        Project base = projectSpace.project().copy();
        List<AbstractOperation> pending = projectSpace.pendingOperations();
        for (int i = pending.size() - 1; i >= 0; i--) {
            pending.get(i).reverse().apply(base);
        }
        return base;
    }
}
