package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Aggregate root of the offline workspace (spec §4.1): the set of checked-out project
 * spaces, the servers they came from, and the sessions used to reach them. Registry state
 * only — materialization and I/O live in the {@link WorkspaceStore}.
 */
public final class Workspace {

    private final String workspaceId;
    private final WorkspaceStore store; // back-reference for lazy open(); null if detached
    private final List<ServerInfo> servers = new ArrayList<>();
    private final List<UserSession> sessions = new ArrayList<>();
    private final List<ProjectSpaceHandle> handles = new ArrayList<>();
    // Registered workspace-directory paths (the folders the Model Explorer groups projects under). Held explicitly so
    // an EMPTY directory persists across a restart; a directory that holds projects is implied by their handles too.
    private final Set<String> directories = new LinkedHashSet<>();

    public Workspace(String workspaceId) { this(workspaceId, null); }

    public Workspace(String workspaceId, WorkspaceStore store) {
        this.workspaceId = workspaceId;
        this.store = store;
    }

    public String workspaceId() { return workspaceId; }

    // --- registry mutators ---
    public void addServer(ServerInfo server) { servers.add(server); }
    public void addSession(UserSession session) { sessions.add(session); }

    /** Register a handle, replacing any existing one with the same local name (upsert). */
    public void addHandle(ProjectSpaceHandle handle) {
        handles.removeIf(h -> h.localName().equals(handle.localName()));
        handles.add(handle);
    }

    /** Drop the handle with the given local name from the registry, if present (spec §4.5 workspace removal). */
    public void removeHandle(String localName) {
        handles.removeIf(h -> h.localName().equals(localName));
    }

    /** Register a workspace-directory path (idempotent); {@code ""} (root) is implicit and not stored. */
    public void addDirectory(String path) {
        if (path != null && !path.isEmpty()) {
            directories.add(path);
        }
    }

    /** Drop a registered workspace-directory path, if present. */
    public void removeDirectory(String path) {
        directories.remove(path);
    }

    /** Drop a registered server by id (spec §13.8 server removal); sessions are cleared separately. */
    public void removeServer(String id) {
        servers.removeIf(s -> s.id().equals(id));
    }

    /** Drop every session held against the given server (spec §13.8 logout / server removal). */
    public void removeSessionsFor(String serverId) {
        sessions.removeIf(u -> u.server().serverId().equals(serverId));
    }

    // --- registry accessors (immutable views) ---
    public List<ProjectSpaceHandle> projectSpaces() { return List.copyOf(handles); }
    public List<ServerInfo> servers() { return List.copyOf(servers); }
    public List<UserSession> sessions() { return List.copyOf(sessions); }

    /** The registered workspace-directory paths (immutable view), in registration order; excludes the root. */
    public Set<String> directories() { return new LinkedHashSet<>(directories); }

    public Optional<ProjectSpaceHandle> handle(String localName) {
        return handles.stream().filter(h -> h.localName().equals(localName)).findFirst();
    }

    /** Materialize a handle into a live project space, lazily and offline (spec §5.3). */
    public ProjectSpace open(ProjectSpaceHandle handle) {
        if (store == null) {
            throw new IllegalStateException("workspace is detached from its store; open via WorkspaceLocator");
        }
        return store.open(handle);
    }
}
