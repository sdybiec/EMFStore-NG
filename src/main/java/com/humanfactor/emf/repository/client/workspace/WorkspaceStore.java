package com.humanfactor.emf.repository.client.workspace;

/**
 * SPI — persistence backend behind the {@link WorkspaceLocator} (spec §15).
 * Default: {@link FilesystemWorkspaceStore}.
 */
public interface WorkspaceStore {

    /** Load the workspace registry, or create an empty one if absent (spec §5.3). */
    Workspace load();

    /** Flush the workspace registry durably (spec §5). */
    void persist(Workspace workspace);
}
