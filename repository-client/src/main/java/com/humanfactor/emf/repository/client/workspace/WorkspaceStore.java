package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;
import java.util.Optional;

/**
 * SPI — persistence backend behind the {@link WorkspaceLocator} (spec §15).
 * Owns the managed store: the workspace registry plus per-project materialized snapshots.
 * Default: {@link FilesystemWorkspaceStore}.
 *
 * <p>The per-project slot is addressed by an <b>opaque {@code String} key</b> — {@link ProjectSpaceHandle#stateKey()},
 * minted by {@link #projectSlot(String)}. Only the store interprets it (a directory path on the filesystem, a database
 * key in a browser). Keeping it a {@code String} rather than a {@code java.nio.file.Path} is what lets this seam — and
 * so the whole client tier — transpile to the browser without a filesystem type (ADR 0015 phase 2).
 */
public interface WorkspaceStore {

    /** Load the workspace registry, or create an empty one if absent (spec §5.3). */
    Workspace load();

    /** Flush the workspace registry durably; secrets/tokens are never written (spec §5, §13.2). */
    void persist(Workspace workspace);

    /** Write the materialized base-state snapshot for a project's slot {@code stateKey}, atomically (spec §5.2). */
    void writeSnapshot(String stateKey, Project baseState);

    /** Read a materialized base-state snapshot for the slot {@code stateKey}, if present (spec §5.2). */
    Optional<Project> readSnapshot(String stateKey);

    /** Materialize a handle offline: base snapshot + replayed pending log (spec §5.3). */
    ProjectSpace open(ProjectSpaceHandle handle);

    /**
     * Enable crash-recoverable durability (header + pending log) for a freshly-materialized {@code space} at the
     * project's slot, before its base snapshot is written (spec §5.2, §14.2). The store owns the backing medium, so it
     * — not the portable {@link WorkspaceLocator} — is where the opaque slot key becomes a concrete location. A store
     * with no durable per-project log leaves this a no-op (an in-memory or read-only store).
     */
    default void enableDurability(ProjectSpace space, ProjectSpaceHandle handle) {
    }

    /** The opaque key for a project's slot under the managed store (spec §5.1); see the class note. */
    String projectSlot(String projectId);

    /**
     * Delete a project's durable state from the managed store — its snapshot, pending log, and state directory (spec
     * §4.5 workspace removal). Local-only: the server copy, if any, is untouched. Best-effort; a store with no durable
     * per-project state leaves this a no-op.
     */
    default void deleteProject(String projectId) {
    }
}
