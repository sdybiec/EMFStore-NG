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
 * minted by {@link #projectSlot(String, String)}. Only the store interprets it (a directory path on the filesystem, a
 * database key in a browser). Keeping it a {@code String} rather than a {@code java.nio.file.Path} is what lets this
 * seam — and so the whole client tier — transpile to the browser without a filesystem type (ADR 0015 phase 2).
 *
 * <p><b>A slot belongs to a replica, not to a project.</b> One project checked out twice under two local names is
 * two replicas with two pending logs, and the key must separate them. It did not: keyed on the project id alone,
 * the second checkout opened a second durable log on the first one's file and rewrote it underneath. On Windows
 * that throws {@code AccessDeniedException} from the rename; on Linux it succeeds, the first replica's handle is
 * left on an unlinked inode, and its pending edits are lost with no error at all.
 */
public interface WorkspaceStore {

    /** Load the workspace registry, or create an empty one if absent (spec §5.3). */
    Workspace load();

    /** Flush the workspace registry durably; secrets/tokens are never written (spec §5, §13.2). */
    void persist(Workspace workspace);

    /** Write the materialized base-state snapshot for a project's slot {@code stateKey}, atomically (spec §5.2). */
    void writeSnapshot(String stateKey, Project baseState);

    /**
     * Writes the snapshot labelled with the {@code version} it is the base of, so a reopen can check it against the
     * version the pending log names. A store that keeps no label writes it unlabelled, which is what this default does.
     */
    default void writeSnapshot(String stateKey, Project baseState, com.humanfactor.emf.repository.version.VersionId version) {
        writeSnapshot(stateKey, baseState);
    }

    /** Read a materialized base-state snapshot for the slot {@code stateKey}, if present (spec §5.2). */
    Optional<Project> readSnapshot(String stateKey);

    /** Materialize a handle offline: base snapshot + replayed pending log (spec §5.3). */
    ProjectSpace open(ProjectSpaceHandle handle);

    /**
     * {@link #open(ProjectSpaceHandle)}, with the snapshot's base passed through {@code projection} before the pending
     * log is replayed onto it (see {@link ProjectProjection}). The default ignores the projection, which is right for
     * a store that never decodes a snapshot of its own; a store that does overrides this.
     */
    default ProjectSpace open(ProjectSpaceHandle handle, ProjectProjection projection) {
        return open(handle);
    }

    /**
     * Enable crash-recoverable durability (header + pending log) for a freshly-materialized {@code space} at the
     * project's slot, before its base snapshot is written (spec §5.2, §14.2). The store owns the backing medium, so it
     * — not the portable {@link WorkspaceLocator} — is where the opaque slot key becomes a concrete location. A store
     * with no durable per-project log leaves this a no-op (an in-memory or read-only store).
     */
    default void enableDurability(ProjectSpace space, ProjectSpaceHandle handle) {
    }

    /**
     * Mints the opaque key for one replica's slot under the managed store (spec §5.1); see the class note.
     *
     * <p>Takes the local name as well as the project id because the local name is what distinguishes two checkouts
     * of one project, and they must not land in the same slot. Allocation rather than a pure function: a store is
     * entitled to avoid a slot it is already using, and the caller persists what it gets back in the handle rather
     * than recomputing it later.
     */
    String projectSlot(String projectId, String localName);

    /**
     * Delete one replica's durable state from the managed store — its snapshot, pending log, and state directory
     * (offline-client spec §4.5 workspace removal). Local-only: the server copy, if any, is untouched.
     * Best-effort; a store with no durable per-project state leaves this a no-op.
     *
     * <p>Addressed by {@code stateKey} rather than by project id, because the id no longer identifies a slot and
     * recomputing a location from it would delete somebody else's replica or nothing at all. The caller always has
     * the key: it is in the handle.
     */
    default void deleteProject(String stateKey) {
    }
}
