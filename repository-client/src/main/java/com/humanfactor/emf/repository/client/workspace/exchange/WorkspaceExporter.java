package com.humanfactor.emf.repository.client.workspace.exchange;

import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.Workspace;
import com.humanfactor.emf.repository.protocol.FormatVersion;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds a {@link WorkspaceExport} from a workspace's managed-store files (offline-client spec §9.4): the registry
 * servers plus, per handle, the materialized {@code state.snap} and {@code pending.log}. Secrets and
 * sessions are never included — the export carries no token (spec §13.2).
 */
public final class WorkspaceExporter {

    public WorkspaceExport export(Workspace workspace) {
        return export(workspace, WorkspaceExport.CURRENT);
    }

    public WorkspaceExport export(Workspace workspace, FormatVersion formatVersion) {
        List<ProjectEntry> projects = new ArrayList<>();
        for (ProjectSpaceHandle handle : workspace.projectSpaces()) {
            projects.add(entry(handle));
        }
        // servers travel (no secrets on them); sessions are deliberately excluded (spec §13.2)
        return WorkspaceExport.of(formatVersion, workspace.servers(), projects, List.of());
    }

    private static ProjectEntry entry(ProjectSpaceHandle handle) {
        Path dir = Path.of(handle.stateKey()); // host-only bundle I/O: the FS store's slot key is a directory path
        try {
            // The base, not the checkpoint: a replica's journal of later moves stays behind, so fold it in here.
            byte[] state = com.humanfactor.emf.repository.client.workspace.FilesystemWorkspaceStore.exportableSnapshot(dir);
            Path pendingFile = dir.resolve("pending.log");
            byte[] pending = Files.exists(pendingFile) ? Files.readAllBytes(pendingFile) : new byte[0];
            return new ProjectEntry(handle.projectId(), handle.localName(), handle.origin().serverId(),
                    handle.baseVersion(), null, state, pending, null);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read project state for " + handle.localName(), e);
        }
    }
}
