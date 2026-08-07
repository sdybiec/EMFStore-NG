package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import java.nio.file.Path;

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

    /** Checkpoint a project space's base state so it can reopen offline (spec §5.2). */
    public void checkpoint(ProjectSpaceHandle handle, ProjectSpace projectSpace) {
        projectSpace.enableDurability(handle.stateDir());          // header + pending.log
        store.writeSnapshot(handle.stateDir(), projectSpace.project()); // state.snap = base (pending empty)
    }
}
