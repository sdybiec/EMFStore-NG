package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import java.util.List;

/**
 * Aggregate root of the offline workspace (spec §4.1): the set of checked-out project
 * spaces, the servers they came from, and the sessions used to reach them.
 */
public final class Workspace {

    private final String workspaceId;

    public Workspace(String workspaceId) { this.workspaceId = workspaceId; }

    public String workspaceId() { return workspaceId; }

    /** Materialize a handle into a live project space, lazily (spec §5.3). */
    public ProjectSpace open(ProjectSpaceHandle handle) {
        throw new UnsupportedOperationException("stub: Workspace.open — spec §5.3");
    }

    public List<ProjectSpaceHandle> projectSpaces() {
        throw new UnsupportedOperationException("stub: Workspace.projectSpaces — spec §4.1");
    }

    public List<ServerInfo> servers() {
        throw new UnsupportedOperationException("stub: Workspace.servers — spec §4.3");
    }

    public List<UserSession> sessions() {
        throw new UnsupportedOperationException("stub: Workspace.sessions — spec §4.4");
    }
}
