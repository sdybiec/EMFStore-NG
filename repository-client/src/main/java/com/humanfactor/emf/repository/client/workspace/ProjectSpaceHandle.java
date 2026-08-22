package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.version.VersionId;
import java.nio.file.Path;

/**
 * Durable descriptor of a checked-out project space (spec §4.1).
 * Materialized on demand into a live {@code ProjectSpace} (spec §5.3).
 *
 * <p>{@code directoryPath} is the project's place in the <b>workspace directory tree</b> — the "/"-separated folder
 * path the Model Explorer groups projects under ({@code ""} = the workspace root). It is purely a workbench-side
 * organization of the local workspace; it is never sent to a server and does not affect the project's server identity.
 */
public record ProjectSpaceHandle(String projectId, String localName, ServerRef origin,
                                 VersionId baseVersion, Path stateDir, String directoryPath) {

    public ProjectSpaceHandle {
        directoryPath = directoryPath == null ? "" : directoryPath; // normalize: null ⇒ workspace root
    }

    /** A handle at the workspace root ({@code directoryPath == ""}); the common case before any grouping. */
    public ProjectSpaceHandle(String projectId, String localName, ServerRef origin,
                              VersionId baseVersion, Path stateDir) {
        this(projectId, localName, origin, baseVersion, stateDir, "");
    }

    /** A copy of this handle placed in a different workspace directory (used by move / rename-directory). */
    public ProjectSpaceHandle withDirectory(String newDirectoryPath) {
        return new ProjectSpaceHandle(projectId, localName, origin, baseVersion, stateDir, newDirectoryPath);
    }
}
