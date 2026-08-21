package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A self-contained, single-process stand-in for a Vellum server, so the sample shell can exercise Share / Commit /
 * Update with no network. It is deliberately <b>not</b> the real sync engine: each shared project's committed change
 * packages are held in memory and a per-project version is advanced; there is only ever one client, so Update never
 * finds a version it has not already produced. A real deployment swaps this for a {@link VellumConnection} backed by
 * the kit's {@code SyncGateway}/{@code ControllerSyncGateway} over an HTTP client.
 *
 * <p>Given the {@link WorkspaceView} so it can flip a project's node to {@link ProjectState#SHARED} on share; commit
 * canonizes and clears the project's own {@link ProjectSpace} pending log, so the editor's dirty state clears exactly
 * as it would against a real server.
 */
public final class InMemoryVellumConnection implements VellumConnection {

    private record ServerProject(List<List<AbstractOperation>> versions) { }

    private final WorkspaceView workspace;
    private final Map<String, ServerProject> server = new ConcurrentHashMap<>();

    public InMemoryVellumConnection(WorkspaceView workspace) {
        this.workspace = workspace;
    }

    @Override
    public boolean isConnected() {
        return true;
    }

    @Override
    public boolean share(ProjectSpaceView project) {
        if (project.state().isOnServer()) {
            return false; // already on a server — only a LOCAL project can be shared
        }
        server.put(project.projectId(), new ServerProject(new ArrayList<>())); // v0 baseline stays in the workspace
        workspace.setState(project, ProjectState.SHARED);
        return true;
    }

    @Override
    public CommitOutcome commit(ProjectSpaceView project, String message) {
        ServerProject serverProject = server.get(project.projectId());
        if (serverProject == null) {
            return new CommitOutcome(false, 0, "not shared");
        }
        ProjectSpace space = project.open();
        space.canonizePending();
        List<AbstractOperation> ops = new ArrayList<>(space.pendingOperations());
        if (ops.isEmpty()) {
            return new CommitOutcome(true, 0, "nothing to commit");
        }
        serverProject.versions().add(ops);
        int version = serverProject.versions().size();
        space.clearPending();
        space.setBaseVersion(VersionId.of(Integer.toString(version)));
        return new CommitOutcome(true, ops.size(), ops.size() + " operation(s) committed as v" + version);
    }

    @Override
    public UpdateOutcome update(ProjectSpaceView project) {
        ServerProject serverProject = server.get(project.projectId());
        if (serverProject == null) {
            return new UpdateOutcome(true, 0, "not shared");
        }
        // Single-client demo: this client is the only committer, so the server never holds versions it has not seen.
        return new UpdateOutcome(true, 0, "up to date");
    }
}
