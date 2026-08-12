package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;
import java.nio.file.Path;
import java.util.Optional;

/**
 * SPI — persistence backend behind the {@link WorkspaceLocator} (spec §15).
 * Owns the managed store: the workspace registry plus per-project materialized snapshots.
 * Default: {@link FilesystemWorkspaceStore}.
 */
public interface WorkspaceStore {

    /** Load the workspace registry, or create an empty one if absent (spec §5.3). */
    Workspace load();

    /** Flush the workspace registry durably; secrets/tokens are never written (spec §5, §13.2). */
    void persist(Workspace workspace);

    /** Write the materialized base-state snapshot for a project space, atomically (spec §5.2). */
    void writeSnapshot(Path stateDir, Project baseState);

    /** Read a materialized base-state snapshot, if present (spec §5.2). */
    Optional<Project> readSnapshot(Path stateDir);

    /** Materialize a handle offline: base snapshot + replayed pending log (spec §5.3). */
    ProjectSpace open(ProjectSpaceHandle handle);

    /** The per-project state directory under the managed store (spec §5.1). */
    Path projectDir(String projectId);

    /**
     * Delete a project's durable state from the managed store — its snapshot, pending log, and state directory (spec
     * §4.5 workspace removal). Local-only: the server copy, if any, is untouched. Best-effort; a store with no durable
     * per-project state leaves this a no-op.
     */
    default void deleteProject(String projectId) {
    }
}
