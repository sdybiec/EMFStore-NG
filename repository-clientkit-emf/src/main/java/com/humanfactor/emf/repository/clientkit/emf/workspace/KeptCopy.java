package com.humanfactor.emf.repository.clientkit.emf.workspace;

import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A copy of a project's model a client kept on disk, and the version it holds: what
 * {@link EmfWorkspaceProject#keep} returns and {@link EmfWorkspace#resume} takes.
 *
 * <p>A client persists the three parts however it likes between sessions — {@link VersionId#value()} is a
 * string, and {@link VersionId#of} reads one back. The file alone is not enough: the version is what tells the
 * server where to continue from, and a file whose version is lost can only be checked out again.
 *
 * @param projectId the project the copy is of
 * @param version   the version the copy holds, with nothing uncommitted on top of it
 * @param file      where the copy is
 */
public record KeptCopy(String projectId, VersionId version, Path file) {

    public KeptCopy {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(file, "file");
    }
}
