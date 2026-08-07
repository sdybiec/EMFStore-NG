package com.humanfactor.emf.repository.client.workspace;

import java.nio.file.Path;

/**
 * Initializes, retrieves, and persists the workspace on the local file system (spec §4.5).
 * The only component that touches the managed store.
 */
public final class WorkspaceLocator {

    private final WorkspaceStore store;

    public WorkspaceLocator(WorkspaceStore store) { this.store = store; }

    public static WorkspaceLocator atRoot(Path root) {
        return new WorkspaceLocator(new FilesystemWorkspaceStore(root));
    }

    /** Open the workspace, creating it if absent (spec §5.3). */
    public Workspace locate() {
        throw new UnsupportedOperationException("stub: WorkspaceLocator.locate — spec §5.3");
    }

    /** Flush all registries (spec §5). */
    public void persist(Workspace workspace) {
        throw new UnsupportedOperationException("stub: WorkspaceLocator.persist — spec §5");
    }

    /** Rebuild the workspace after a crash: base snapshot + replayed pending (spec §5.3). */
    public Workspace recover() {
        throw new UnsupportedOperationException("stub: WorkspaceLocator.recover — spec §5.3");
    }
}
