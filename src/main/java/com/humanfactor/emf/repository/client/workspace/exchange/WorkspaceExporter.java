package com.humanfactor.emf.repository.client.workspace.exchange;

import com.humanfactor.emf.repository.client.workspace.Workspace;
import java.nio.file.Path;

/** Drives export / exportProject; secrets scrubbed by default (spec §9.4). */
public final class WorkspaceExporter {

    public WorkspaceExport export(Workspace workspace, Path target) {
        throw new UnsupportedOperationException("stub: WorkspaceExporter.export — spec §9.4");
    }

    public WorkspaceExport exportProject(Workspace workspace, String localName, Path target) {
        throw new UnsupportedOperationException("stub: WorkspaceExporter.exportProject — spec §9.4");
    }
}
