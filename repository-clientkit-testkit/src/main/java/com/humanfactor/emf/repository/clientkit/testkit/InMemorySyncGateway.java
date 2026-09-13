package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.workspace.ConflictSurface;
import com.humanfactor.emf.repository.client.PendingUpdate;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.List;

/**
 * An in-memory {@link SyncGateway} that actually implements the sync protocol, for use as the fake half of
 * {@link SyncGatewayContract} and as the shared double for the commit/update view-model tests.
 *
 * <p>It is deliberately <b>not</b> a stub. A gateway whose {@code commit} does not clear the pending log and whose
 * {@code update} changes nothing can be made to satisfy any assertion about what a view-model displays, and can
 * satisfy no assertion about the seam — which is why the private fakes it replaces could not be promoted here.
 * This one keeps a working copy, a pending log and a linear server history, and moves them the way the protocol
 * says: commit drains the pending log, update applies the incoming span, a conflict changes nothing at all.
 *
 * <p><b>What it shares with the production binding, and why that is sound.</b> Conflict detection and merging come
 * from the same core primitives the real gateway uses ({@link ConflictSurface}, {@link Merger}), so this contract
 * cannot report a defect in the merge algebra — that algebra has its own suites, its own parity corpus against the
 * transpiled engine, and its own torture tiers. What the contract is for is the layer above: whether a gateway
 * drains, preserves, advances and aborts when the protocol says it must. Those are the parts each binding
 * implements for itself, and therefore the parts that can disagree.
 *
 * <p>Build one with {@link #clean}, then {@link #record} local operations and {@link #serverCommits} incoming ones
 * to put it in whichever state a test needs.
 */
public final class InMemorySyncGateway implements SyncGateway {

    private final Project project;
    private final List<AbstractOperation> pending = new ArrayList<>();
    /** The server's linear history: one committed span per version, oldest first. */
    private final List<List<AbstractOperation>> serverSpans = new ArrayList<>();
    /** How far into {@link #serverSpans} this client has taken. */
    private int base;

    private final Merger merger = new Merger();
    private final ConflictSurface surface = new ConflictSurface();

    private InMemorySyncGateway(Project project) {
        this.project = project;
    }

    /** A gateway over an empty working copy, at the server's head, with nothing pending. */
    public static InMemorySyncGateway clean() {
        return new InMemorySyncGateway(new InMemoryProject());
    }

    /** A gateway over {@code project}, at the server's head, with nothing pending. */
    public static InMemorySyncGateway over(Project project) {
        return new InMemorySyncGateway(project);
    }

    /** Records local operations, applying them to the working copy exactly as an editor would. */
    public InMemorySyncGateway record(AbstractOperation... operations) {
        for (AbstractOperation op : operations) {
            op.apply(project);
            pending.add(op);
        }
        return this;
    }

    /** Adds one committed version to the server's history, ahead of wherever this client currently is. */
    public InMemorySyncGateway serverCommits(AbstractOperation... operations) {
        serverSpans.add(List.of(operations));
        return this;
    }

    /** The working copy, for a test that wants to assert what the protocol did to it. */
    public Project project() {
        return project;
    }

    // ---- SyncGateway ---------------------------------------------------------------------------------------------

    @Override
    public List<AbstractOperation> pendingCanonized() {
        return Canonization.canonize(pending);
    }

    @Override
    public CommitResult commit(LogMessage log) {
        if (pending.isEmpty()) {
            return new CommitResult(CommitResult.Status.NOTHING_TO_COMMIT, version(base));
        }
        if (base < serverSpans.size()) {
            return new CommitResult(CommitResult.Status.REJECTED, null); // stale: the caller must update first
        }
        serverSpans.add(List.copyOf(pending));
        base = serverSpans.size();
        pending.clear();
        return new CommitResult(CommitResult.Status.COMMITTED, version(base));
    }

    @Override
    public UpdatePreview previewUpdate() {
        // Advisory by construction: it reads the span and touches nothing.
        if (base >= serverSpans.size()) {
            return UpdatePreview.upToDate(version(base));
        }
        return new UpdatePreview(version(base), version(serverSpans.size()), incoming(), serverSpans.size() - base);
    }

    @Override
    public UpdateResult update() {
        if (base >= serverSpans.size()) {
            return new UpdateResult(UpdateResult.Status.UP_TO_DATE, version(base));
        }
        if (!pending.isEmpty()) {
            // Local work plus divergence is not a fast-forward — the pending operations would need re-recording
            // against the new base. That is the merge path (resolveWith), so the abort-only update refuses, and
            // does so whether or not anything actually contends.
            return new UpdateResult(UpdateResult.Status.CONFLICT, version(serverSpans.size())); // untouched
        }
        applyIncoming(incoming());
        return new UpdateResult(UpdateResult.Status.UPDATED, version(base));
    }

    /**
     * The network half, modelled: what this "server" has that we do not, and the base we asked from.
     *
     * <p>Implemented rather than inherited. The seam gives both members a throwing default for a binding that
     * genuinely cannot separate the two, and this one can — so inheriting it would have made a complete binding
     * report an incapacity it does not have, and made every conformance run pass without exercising the split.
     * {@code SyncGatewayContract} covers both members precisely so a binding finds that out here.
     */
    @Override
    public PendingUpdate fetchUpdate() {
        return new PendingUpdate(new UpdateSpan(version(serverSpans.size()), incoming()), version(base));
    }

    @Override
    public UpdateResult applyUpdate(PendingUpdate fetched, ProgressSink progress) {
        if (!version(base).equals(fetched.base())) {
            // The same refusal the controller makes, for the same reason: these operations were diffed against a
            // state this workspace has left. A test double that accepted them would let a host ship a bug the
            // production binding refuses.
            throw new IllegalStateException("the workspace moved from " + fetched.base().value() + " to "
                    + version(base).value() + " between fetching this update and applying it; fetch again");
        }
        if (base >= serverSpans.size()) {
            return new UpdateResult(UpdateResult.Status.UP_TO_DATE, version(base));
        }
        if (!pending.isEmpty()) {
            return new UpdateResult(UpdateResult.Status.CONFLICT, version(serverSpans.size())); // untouched
        }
        ProgressSink sink = ProgressSink.guarded(progress);
        List<AbstractOperation> span = fetched.span().operations();
        sink.begin("Applying incoming changes", span.size());
        try {
            span.forEach(op -> op.apply(project));
            base = serverSpans.size();
            span.forEach(op -> sink.worked(1));
        } finally {
            sink.done();
        }
        return new UpdateResult(UpdateResult.Status.UPDATED, version(base));
    }

    @Override
    public SyncResult sync(LogMessage log) {
        UpdateResult updated = update();
        if (updated.isConflict()) {
            return new SyncResult(SyncResult.Status.CONFLICT, version(serverSpans.size())); // untouched, as update() left it
        }
        CommitResult committed = commit(log);
        return committed.isCommitted()
                ? new SyncResult(SyncResult.Status.SYNCED, committed.newVersion())
                : new SyncResult(SyncResult.Status.SYNCED, version(base)); // nothing to commit: the update alone is the unit of work
    }

    @Override
    public ConflictInbox conflicts() {
        if (base >= serverSpans.size()) {
            return new ConflictInbox(List.of(), List.of());
        }
        return surface.inbox(project, List.copyOf(pending), incoming());
    }

    @Override
    public UpdateResult resolveWith(InteractiveMergePolicy.MergeChoicePrompt prompt) {
        if (base >= serverSpans.size()) {
            return new UpdateResult(UpdateResult.Status.UP_TO_DATE, version(base));
        }
        List<AbstractOperation> incoming = incoming();
        MergeResult merged = merger.merge(project, List.copyOf(pending), incoming, new InteractiveMergePolicy(prompt));
        if (merged.isAborted()) {
            return new UpdateResult(UpdateResult.Status.CONFLICT, version(serverSpans.size())); // aborted: nothing moved
        }
        base = serverSpans.size();
        pending.clear();
        pending.addAll(merged.mergedPending());
        return new UpdateResult(UpdateResult.Status.MERGED, version(base));
    }

    // ---- internals -----------------------------------------------------------------------------------------------

    /** The operations committed to the server since this client's base, oldest first. */
    private List<AbstractOperation> incoming() {
        List<AbstractOperation> span = new ArrayList<>();
        for (int i = base; i < serverSpans.size(); i++) {
            span.addAll(serverSpans.get(i));
        }
        return span;
    }

    private void applyIncoming(List<AbstractOperation> incoming) {
        incoming.forEach(op -> op.apply(project));
        base = serverSpans.size();
    }

    /** A stable synthetic version id for a position in the history; {@code v0} is the empty repository. */
    private static VersionId version(int position) {
        return VersionId.of("v" + position);
    }
}
