package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A client {@link VellumConnection} against an {@link InMemoryVellumServer}, so the sample shell can exercise Share /
 * Commit / Update with no network. One connection per {@link WorkspaceView} models one client; several connections
 * over the <em>same</em> server model several clients, which is what the two-client incoming-update path needs: client
 * A commits, and client B's {@link #update} pulls A's operations and applies them to B's model.
 *
 * <p>It is deliberately not the real sync engine — no conflict detection, and Update simply {@code apply}s the pulled
 * operations onto the client's {@link ProjectSpace} project. That is enough for the demo's clean flow (a client with no
 * local pending edits pulls a collaborator's committed change); a real deployment swaps this for a connection backed by
 * the kit's {@code SyncGateway}/{@code ControllerSyncGateway} over an HTTP client.
 */
public final class InMemoryVellumConnection implements VellumConnection {

    private final InMemoryVellumServer server;
    private final WorkspaceView workspace;
    private final Map<String, Integer> at = new ConcurrentHashMap<>(); // this client's server version, per project

    /** A private single-client connection with its own fresh server. */
    public InMemoryVellumConnection(WorkspaceView workspace) {
        this(new InMemoryVellumServer(), workspace);
    }

    /** A connection to a shared server — several of these (each with its own workspace) model several clients. */
    public InMemoryVellumConnection(InMemoryVellumServer server, WorkspaceView workspace) {
        this.server = server;
        this.workspace = workspace;
    }

    public InMemoryVellumServer server() {
        return server;
    }

    @Override
    public boolean isConnected() {
        return true;
    }

    @Override
    public boolean share(ProjectSpaceView project) {
        if (project.state().isOnServer()) {
            return false; // only a LOCAL project can be shared
        }
        server.share(project.projectId(), project.open().project());
        workspace.setState(project, ProjectState.SHARED);
        at.put(project.projectId(), 0);
        return true;
    }

    /** Check out an already-shared project into this connection's workspace: a fresh SHARED node at v0. */
    public ProjectSpaceView checkout(String projectId, String localName) {
        Project baseline = server.baseline(projectId);
        if (baseline == null) {
            return null;
        }
        ProjectSpaceView node = workspace.createLocal(projectId, localName, baseline);
        workspace.setState(node, ProjectState.SHARED);
        at.put(projectId, 0);
        return node;
    }

    @Override
    public CommitOutcome commit(ProjectSpaceView project, String message) {
        if (!server.isShared(project.projectId())) {
            return new CommitOutcome(false, 0, "not shared");
        }
        ProjectSpace space = project.open();
        space.canonizePending();
        List<AbstractOperation> ops = new ArrayList<>(space.pendingOperations());
        if (ops.isEmpty()) {
            return new CommitOutcome(true, 0, "nothing to commit");
        }
        int head = server.commit(project.projectId(), ops);
        space.clearPending();
        space.setBaseVersion(VersionId.of(Integer.toString(head)));
        at.put(project.projectId(), head);
        return new CommitOutcome(true, ops.size(), ops.size() + " operation(s) committed as v" + head);
    }

    @Override
    public UpdateOutcome update(ProjectSpaceView project) {
        if (!server.isShared(project.projectId())) {
            return new UpdateOutcome(true, 0, "not shared");
        }
        int base = at.getOrDefault(project.projectId(), 0);
        List<AbstractOperation> incoming = server.changesSince(project.projectId(), base);
        if (incoming.isEmpty()) {
            return new UpdateOutcome(true, 0, "up to date");
        }
        ProjectSpace space = project.open();
        for (AbstractOperation op : incoming) {
            op.apply(space.project()); // applied directly, not through the command stack: not re-recorded as local
        }
        int head = server.head(project.projectId());
        space.setBaseVersion(VersionId.of(Integer.toString(head)));
        at.put(project.projectId(), head);
        return new UpdateOutcome(false, incoming.size(), incoming.size() + " change(s) pulled to v" + head);
    }
}
