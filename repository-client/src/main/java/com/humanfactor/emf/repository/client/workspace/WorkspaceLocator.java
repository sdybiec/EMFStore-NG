package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.nio.file.Path;
import java.util.List;

/**
 * Initializes, retrieves, and persists the workspace on the local file system (offline-client spec §4.5).
 * The only component the rest of the SDK uses to reach the managed {@link WorkspaceStore}.
 */
public final class WorkspaceLocator {

    private final WorkspaceStore store;
    private volatile ProjectProjection projection = ProjectProjection.NEUTRAL;

    public WorkspaceLocator(WorkspaceStore store) { this.store = store; }

    /**
     * Sets what spaces opened from now on hold (see {@link ProjectProjection}); null restores the neutral projection.
     * A space already open keeps the project it opened with.
     */
    public void useProjection(ProjectProjection projection) {
        this.projection = projection == null ? ProjectProjection.NEUTRAL : projection;
    }

    public static WorkspaceLocator atRoot(Path root) {
        return new WorkspaceLocator(new FilesystemWorkspaceStore(root));
    }

    /** Open the workspace registry, creating an empty one if absent (spec §5.3). */
    public Workspace locate() { return store.load(); }

    /** Flush the workspace registry (spec §5). */
    public void persist(Workspace workspace) { store.persist(workspace); }

    /** Reload the registry from disk after a crash (spec §5.3). */
    public Workspace recover() { return store.load(); }

    /**
     * Materialize a handle offline: base snapshot + replayed pending (spec §5.3), through the current projection, which
     * is told once the space is complete.
     */
    public ProjectSpace open(ProjectSpaceHandle handle) {
        ProjectProjection current = projection; // one projection per open, even if it is replaced meanwhile
        ProjectSpace space = store.open(handle, current);
        current.opened(space);
        return space;
    }

    /** Mints the opaque key for one replica's slot under the managed store (spec §5.1). */
    public String projectSlot(String projectId, String localName) {
        return store.projectSlot(projectId, localName);
    }

    /** Delete one replica's durable state from the managed store (offline-client spec §4.5). Best-effort. */
    public void deleteProject(String stateKey) { store.deleteProject(stateKey); }

    /**
     * First-time checkpoint at checkout: enable durability (header + pending.log), then snapshot the base. Durability
     * is delegated to the {@link WorkspaceStore}, which owns the backing medium — so this locator stays free of any
     * filesystem type and transpiles to the browser (ADR 0015 phase 2).
     */
    public void checkpoint(ProjectSpaceHandle handle, ProjectSpace projectSpace) {
        store.enableDurability(projectSpace, handle);
        snapshot(handle, projectSpace);
    }

    /** Refresh the base-state snapshot (spec §5.2); the header/pending.log are maintained by ProjectSpace. */
    public void snapshot(ProjectSpaceHandle handle, ProjectSpace projectSpace) {
        store.writeSnapshot(handle.stateKey(), baseStateOf(projectSpace), projectSpace.baseVersion());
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
