package com.humanfactor.emf.repository.client.workspace;

import java.nio.file.Path;

/** Default managed-store impl: the on-disk layout of spec §5.1. */
public final class FilesystemWorkspaceStore implements WorkspaceStore {

    private final Path root;

    public FilesystemWorkspaceStore(Path root) { this.root = root; }

    public Path root() { return root; }

    @Override public Workspace load() {
        throw new UnsupportedOperationException("stub: FilesystemWorkspaceStore.load — spec §5.3");
    }

    @Override public void persist(Workspace workspace) {
        throw new UnsupportedOperationException("stub: FilesystemWorkspaceStore.persist — spec §5.2");
    }
}
