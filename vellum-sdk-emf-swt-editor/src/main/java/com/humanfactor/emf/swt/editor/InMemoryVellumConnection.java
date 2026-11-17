package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.workspace.ConflictSurface;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.merge.MergeDescriptions;
import com.humanfactor.emf.repository.clientkit.merge.MergeRow;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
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
    private final String clientId = "client-" + java.util.UUID.randomUUID(); // identifies this client's lock holds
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
        int head = server.commit(project.projectId(), ops, clientId);
        if (head < 0) {
            return new CommitOutcome(false, 0, "locked by another client"); // a pessimistic sync lock is held
        }
        space.clearPending();
        space.setBaseVersion(VersionId.of(Integer.toString(head)));
        at.put(project.projectId(), head);
        return new CommitOutcome(true, ops.size(), ops.size() + " operation(s) committed as v" + head);
    }

    @Override
    public UpdateOutcome update(ProjectSpaceView project) {
        if (!server.isShared(project.projectId())) {
            return UpdateOutcome.clean(true, 0, "not shared");
        }
        int base = at.getOrDefault(project.projectId(), 0);
        List<AbstractOperation> incoming = server.changesSince(project.projectId(), base);
        if (incoming.isEmpty()) {
            return UpdateOutcome.clean(true, 0, "up to date");
        }
        ProjectSpace space = project.open();
        int head = server.head(project.projectId());
        List<AbstractOperation> local = space.pendingOperations();

        if (local.isEmpty()) {
            // Fast-forward: no local edits, so the incoming operations apply straight onto the base.
            for (AbstractOperation op : incoming) {
                op.apply(space.project()); // applied directly, not through the command stack: not re-recorded as local
            }
            space.setBaseVersion(VersionId.of(Integer.toString(head)));
            at.put(project.projectId(), head);
            return UpdateOutcome.clean(false, incoming.size(), incoming.size() + " change(s) pulled to v" + head);
        }

        // Local edits are present — run the real conflict detector over (current base, local, incoming).
        ConflictInbox inbox = new ConflictSurface().inbox(space.project(), local, incoming);
        MergeSession session = new MergeSession(inbox, MergeDescriptions.forInbox(space.project(), inbox));
        InMemoryMerge merge = new InMemoryMerge(project, space, local, incoming, session, head);
        if (!session.hasConflicts()) {
            merge.apply(); // independent changes — rebase and land immediately, no dialog
            return UpdateOutcome.clean(false, incoming.size(), "auto-merged " + incoming.size() + " change(s) to v" + head);
        }
        // Hard conflicts — hand the merge back for the caller to resolve (a merge dialog), then apply.
        return new UpdateOutcome(false, 0, session.rows().size() + " conflict(s) to resolve", merge);
    }

    @Override
    public SyncOutcome sync(ProjectSpaceView project, String message) {
        if (!server.isShared(project.projectId())) {
            return new SyncOutcome(SyncOutcome.Status.NOT_SHARED, 0, 0, "not shared");
        }
        // Pessimistic sync (spec §7.3): take the project's lock for the whole update-then-commit, so no competing
        // writer can interleave. A real client's SynchronizationController.sync does exactly this over the server's
        // acquireLock/releaseLock; here it is the in-memory lock.
        String token = server.acquireLock(project.projectId(), clientId);
        if (token == null) {
            return new SyncOutcome(SyncOutcome.Status.LOCKED, 0, 0, "locked by another client");
        }
        try {
            UpdateOutcome pulled = update(project);
            if (pulled.conflict() != null) {
                // Abort-only, like the SDK's sync(log): do not merge under the lock — release it and ask the caller to
                // update/resolve first, then re-sync. The workspace is untouched (update did not apply on conflict).
                return new SyncOutcome(SyncOutcome.Status.CONFLICT, 0, 0,
                        "conflicting changes on the server — Update to resolve, then Sync");
            }
            CommitOutcome committed = commit(project, message); // under the held lock: our own commit is allowed
            SyncOutcome.Status status = pulled.applied() > 0 ? SyncOutcome.Status.MERGED : SyncOutcome.Status.SYNCED;
            String detail = syncDetail(pulled.applied(), committed);
            return new SyncOutcome(status, pulled.applied(), committed.operations(), detail);
        } finally {
            server.releaseLock(project.projectId(), token);
        }
    }

    private static String syncDetail(int pulled, CommitOutcome committed) {
        String pull = pulled == 0 ? "nothing to pull" : "pulled " + pulled + " change(s)";
        String push = committed.operations() == 0 ? "nothing to commit" : "committed " + committed.operations();
        return "locked sync: " + pull + ", " + push;
    }

    /** A {@link VellumConnection.Merge} over the kit's {@link MergeSession} + core {@link Merger}. */
    private final class InMemoryMerge implements Merge {

        private final ProjectSpaceView project;
        private final ProjectSpace space;
        private final List<AbstractOperation> local;
        private final List<AbstractOperation> incoming;
        private final MergeSession session;
        private final int head;

        InMemoryMerge(ProjectSpaceView project, ProjectSpace space, List<AbstractOperation> local,
                      List<AbstractOperation> incoming, MergeSession session, int head) {
            this.project = project;
            this.space = space;
            this.local = local;
            this.incoming = incoming;
            this.session = session;
            this.head = head;
        }

        @Override
        public List<String> rows() {
            return session.rows().stream().map(MergeRow::description).toList();
        }

        @Override
        public void choose(int row, boolean mine) {
            session.resolve(row, mine ? MergeChoice.ACCEPT_LOCAL : MergeChoice.ACCEPT_INCOMING);
        }

        @Override
        public void keepAllMine() {
            session.keepAllLocal();
        }

        @Override
        public void keepAllTheirs() {
            session.keepAllIncoming();
        }

        @Override
        public boolean isComplete() {
            return session.isComplete();
        }

        @Override
        public int apply() {
            // Merger rebases the local ops over the incoming ones per the chosen sides, ON space.project(): it rewinds
            // the local edits, applies the incoming span and re-applies what is kept, so the project already holds the
            // merged state when it returns, and mergedPending is what stays. The merge core's WorkspaceSession relies
            // on exactly that. This method used to apply the incoming span a second time here, which a rename survives
            // and an added element does not: its id landed twice in the owner's list. EMF's unique containment lists
            // collapse the duplicate when an editor rebuilds, so it never showed; the space was wrong all the same.
            MergeResult result = new Merger().merge(space.project(), local, incoming,
                    new InteractiveMergePolicy(session.prompt()));
            if (!result.isMerged()) {
                // On abort Merger leaves the workspace untouched. Landing the incoming span over unrewound local edits,
                // as the old loop did in this case, would silently mix the two; refuse instead.
                throw new IllegalStateException("the merge did not complete (" + result.status()
                        + "); resolve every row before applying it");
            }
            space.clearPending();
            for (AbstractOperation op : result.mergedPending()) {
                space.record(op); // the surviving local edits become the new pending, to commit later
            }
            space.setBaseVersion(VersionId.of(Integer.toString(head)));
            at.put(project.projectId(), head);
            return incoming.size();
        }
    }
}
