package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.AlwaysConflictDetection;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Synchronization protocols (spec §7): commit, update, sync, offline reconcile. */
class SynchronizationControllerTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "msg");

    private RepositoryService server;

    @BeforeEach
    void setUp() {
        server = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        server.share(P, initial, log);
    }

    /** A client that has checked out the trunk head into a fresh ProjectSpace. */
    private SynchronizationController checkout(String clientId) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace ps = new ProjectSpace(P, co.project(), co.version());
        return new SynchronizationController(server, ps, "trunk",
                new AlwaysConflictDetection(), clientId);
    }

    private ApiChangeRecorder recorderFor(SynchronizationController c) {
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(c.projectSpace());
        return rec;
    }

    @Test
    void commitCreatesVersionAndClearsPending() {
        SynchronizationController a = checkout("A");
        recorderFor(a).setAttribute(book, "title", "EMF");

        CommitResult result = a.commit(log);
        assertTrue(result.isCommitted());
        assertFalse(a.projectSpace().hasPendingOperations());
        assertEquals(result.newVersion(), a.projectSpace().baseVersion());
    }

    @Test
    void editThenUndoCommitsNothing() {
        // Recording an operation and then its inverse (the shape an undo records) canonizes to empty on
        // commit — spec §5.3 — so no version is created.
        SynchronizationController a = checkout("A");
        VersionId base = a.projectSpace().baseVersion();
        AbstractOperation set = new AttributeOperation(book, "title", "v0", "v1");
        a.projectSpace().record(set);
        a.projectSpace().record(set.reverse());

        CommitResult result = a.commit(log);
        assertEquals(CommitResult.Status.NOTHING_TO_COMMIT, result.status());
        assertEquals(base, a.projectSpace().baseVersion(), "head is unchanged — nothing was stored");
        assertFalse(a.projectSpace().hasPendingOperations());
    }

    @Test
    void sequentialSetsCommitAsOneMergedOperation() {
        // Two sequential sets on the same feature (A→B, B→C) are stored as a single A→C on commit.
        SynchronizationController a = checkout("A");
        VersionId base = a.projectSpace().baseVersion();
        a.projectSpace().record(new AttributeOperation(book, "title", "v0", "v1"));
        a.projectSpace().record(new AttributeOperation(book, "title", "v1", "v2"));

        CommitResult result = a.commit(log);
        assertTrue(result.isCommitted());

        List<AbstractOperation> stored = server.getChanges(P, base, result.newVersion());
        assertEquals(List.of(new AttributeOperation(book, "title", "v0", "v2")), stored,
                "the committed version carries the merged set, not the redundant pair");
    }

    @Test
    void anIncomingSpanThatNetsToNothingDoesNotBlockUpdate() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B"); // both based on v0
        VersionId v0 = b.projectSpace().baseVersion();

        // A makes two commits that cancel out: set the title, then revert it to the original (absent).
        recorderFor(a).setAttribute(book, "title", "X");
        a.commit(log); // v1
        recorderFor(a).setAttribute(book, "title", null);
        VersionId v2 = a.commit(log).newVersion(); // v2 — the net effect over v0→v2 is nothing

        // The raw span is two operations, so the coarse AlwaysConflictDetection would spuriously block B's
        // update. Canonizing incoming collapses it to empty, so B updates cleanly with its pending intact.
        assertEquals(2, server.getChanges(P, v0, v2).size(), "the raw span is non-empty");
        recorderFor(b).setAttribute(book, "title", "from-B");
        UpdateResult r = b.update();
        assertEquals(UpdateResult.Status.UPDATED, r.status(), "a net-zero incoming span must not conflict");
        assertTrue(b.projectSpace().hasPendingOperations(), "B's local pending is untouched");
    }

    @Test
    void aLocalEditThenUndoDoesNotConflictWithIncoming() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B"); // both based on v0

        // A commits a real change to title.
        recorderFor(a).setAttribute(book, "title", "from-A");
        a.commit(log); // v1

        // B edits the SAME feature locally, then undoes it — the raw pending is two ops that net to nothing.
        ApiChangeRecorder recB = recorderFor(b);
        recB.setAttribute(book, "title", "from-B");
        recB.setAttribute(book, "title", null); // revert to the original
        assertTrue(b.projectSpace().hasPendingOperations(), "raw pending is non-empty (two ops)");

        // Raw, B's pending overlaps A's title change and would spuriously conflict under coarse detection.
        // Canonizing the local pending to empty removes the false conflict, so B updates cleanly.
        UpdateResult r = b.update();
        assertEquals(UpdateResult.Status.UPDATED, r.status(), "a net-zero local pending must not conflict");
        assertEquals("from-A", b.projectSpace().project().element(book).getAttribute("title"));
    }

    @Test
    void aCommitDoesNotRewriteOrEmptyTheDurablePendingLog(@TempDir Path dir) {
        // A durable client with redundant pending — two sequential title sets that canonize to one.
        CheckoutResult co = server.checkout(P);
        ProjectSpace ps = new ProjectSpace(P, co.project(), co.version());
        ps.enableDurability(dir, ProjectSpace.DurabilityMode.SYNC_EACH);
        ApiChangeRecorder recB = new ApiChangeRecorder();
        recB.install(ps);
        recB.setAttribute(book, "title", "a");
        recB.setAttribute(book, "title", "b");
        List<AbstractOperation> recorded = ps.pendingOperations();
        assertEquals(2, recorded.size(), "raw pending holds both sets");

        // Advance the server head so this client's commit is rejected (stale base).
        SynchronizationController a = checkout("A");
        recorderFor(a).setAttribute(book, "subtitle", "from-A");
        assertTrue(a.commit(log).isCommitted());

        SynchronizationController b = new SynchronizationController(server, ps, "trunk",
                new AlwaysConflictDetection(), "B");
        assertTrue(b.commit(log).isRejected(), "stale base → rejected");

        // The commit attempt must not have rewritten (truncate-then-refill) or emptied the durable log: a
        // crash during commit could otherwise have lost B's offline work. Recovery still yields exactly the
        // recorded pending.
        // The pre-restart session ends here, because that is what a restart is. Left open it puts a
        // second handle on the same pending.log: free on Linux, and on Windows it refuses the rename
        // that FilePendingLog.rebase makes on the next commit.
        ps.close();
        ProjectSpace recovered = ProjectSpace.recover(dir, bookBaseProject());
        assertEquals(recorded, recovered.pendingOperations(), "durable pending is intact after a commit attempt");
        recovered.close();
    }

    private InMemoryProject bookBaseProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void canonizeOnCommitIsCorrectOnPendingRecoveredFromaGroupCommitLog(@TempDir Path dir) {
        // Record redundant pending under GROUP_COMMIT (no explicit flush): two sequential title sets.
        CheckoutResult co = server.checkout(P);
        VersionId base = co.version();
        ProjectSpace ps = new ProjectSpace(P, co.project(), base);
        ps.enableDurability(dir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        rec.setAttribute(book, "title", "a");
        rec.setAttribute(book, "title", "b");

        // Simulate a process restart: group-commit records are already in the file, so recovery gets them.
        // The pre-restart session ends here, because that is what a restart is. Left open it puts a
        // second handle on the same pending.log: free on Linux, and on Windows it refuses the rename
        // that FilePendingLog.rebase makes on the next commit.
        ps.close();
        ProjectSpace recovered = ProjectSpace.recover(dir, bookBaseProject());
        assertEquals(2, recovered.pendingOperations().size(), "group-commit records survive a process restart");

        // Commit the recovered pending. Canonize-on-commit reads the in-memory pending (mode-independent) and
        // merges the two sets into one on the wire — correct on group-committed, recovered pending.
        SynchronizationController sync = new SynchronizationController(server, recovered, "trunk",
                new AlwaysConflictDetection(), "B");
        CommitResult result = sync.commit(log);
        assertTrue(result.isCommitted());
        assertEquals(List.of(new AttributeOperation(book, "title", null, "b")),
                server.getChanges(P, base, result.newVersion()),
                "the committed version carries the canonized (merged) change");
        recovered.close();
    }

    @Test
    void aSuccessfulGroupCommitCommitDurablyClearsPending(@TempDir Path dir) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace ps = new ProjectSpace(P, co.project(), co.version());
        ps.enableDurability(dir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        rec.setAttribute(book, "title", "committed");

        SynchronizationController sync = new SynchronizationController(server, ps, "trunk",
                new AlwaysConflictDetection(), "B");
        CommitResult result = sync.commit(log);
        assertTrue(result.isCommitted());

        // clearPending() force-truncates the log on success even under group-commit, and the header advanced,
        // so recovery shows no pending at the new base — no double-commit on restart.
        // The pre-restart session ends here, because that is what a restart is. Left open it puts a
        // second handle on the same pending.log: free on Linux, and on Windows it refuses the rename
        // that FilePendingLog.rebase makes on the next commit.
        ps.close();
        ProjectSpace recovered = ProjectSpace.recover(dir, bookBaseProject());
        assertFalse(recovered.hasPendingOperations(), "durable log cleared on a successful group-commit commit");
        assertEquals(result.newVersion(), recovered.baseVersion());
        recovered.close();
    }

    @Test
    void aDurableTokenSurvivesRestartAndDeduplicatesaRetriedCommit(@TempDir Path dir) {
        // A durable client records an offline edit and reserves its commit token (write-ahead).
        CheckoutResult co = server.checkout(P);
        VersionId v0 = co.version();
        ProjectSpace ps = new ProjectSpace(P, co.project(), v0);
        ps.enableDurability(dir, ProjectSpace.DurabilityMode.SYNC_EACH);
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        rec.setAttribute(book, "title", "offline");
        CommitToken token = ps.currentCommitToken();

        // The first commit reached the server (recorded token → v1) but its ACK was lost and the client
        // crashed before clearing pending — reproduce that server-side effect under the same token.
        Version v1 = server.commit(P, "trunk", v0,
                new ChangePackage(ps.pendingOperations(), log), log, "B", token);

        // Restart: recover pending AND the token from disk, then retry.
        // The pre-restart session ends here, because that is what a restart is. Left open it puts a
        // second handle on the same pending.log: free on Linux, and on Windows it refuses the rename
        // that FilePendingLog.rebase makes on the next commit.
        ps.close();
        ProjectSpace recovered = ProjectSpace.recover(dir, bookBaseProject());
        assertEquals(token, recovered.commitToken(), "the commit token survived the restart");
        SynchronizationController sync = new SynchronizationController(server, recovered, "trunk",
                new AlwaysConflictDetection(), "B");
        CommitResult result = sync.commit(log);

        // De-duplicated to the original version despite the now-stale base — no duplicate appended.
        assertTrue(result.isCommitted());
        assertEquals(v1.id(), result.newVersion(), "retry deduplicated to the original version");
        assertEquals(2, server.getHistory(P, "trunk").size(), "no duplicate version appended");
        assertFalse(recovered.hasPendingOperations());
        assertNull(recovered.commitToken(), "token cleared after the confirmed (deduped) commit");
        recovered.close();
    }

    @Test
    void eachCommittedBatchGetsaFreshToken(@TempDir Path dir) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace ps = new ProjectSpace(P, co.project(), co.version());
        ps.enableDurability(dir, ProjectSpace.DurabilityMode.SYNC_EACH);
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        SynchronizationController sync = new SynchronizationController(server, ps, "trunk",
                new AlwaysConflictDetection(), "B");

        rec.setAttribute(book, "title", "one");
        assertTrue(sync.commit(log).isCommitted());
        assertNull(ps.commitToken(), "token cleared after a confirmed commit");

        // A new batch must get a fresh token, or it would be deduped to the first commit and lost.
        rec.setAttribute(book, "title", "two");
        assertTrue(sync.commit(log).isCommitted());
        assertEquals(3, server.getHistory(P, "trunk").size(), "the second batch is a new version, not deduped");
        assertEquals("two", server.checkout(P).project().element(book).getAttribute("title"));
        ps.close();
    }

    @Test
    void aLingeringTokenWithNoPendingIsNormalizedAwayOnRecovery(@TempDir Path dir) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace ps = new ProjectSpace(P, co.project(), co.version());
        ps.enableDurability(dir, ProjectSpace.DurabilityMode.SYNC_EACH);
        ApiChangeRecorder rec = new ApiChangeRecorder();
        rec.install(ps);
        rec.setAttribute(book, "title", "x");
        ps.currentCommitToken();  // token persisted to the header
        ps.clearPending();        // pending emptied; the header token lingers (crash before clearCommitToken)

        // The pre-restart session ends here, because that is what a restart is. Left open it puts a
        // second handle on the same pending.log: free on Linux, and on Windows it refuses the rename
        // that FilePendingLog.rebase makes on the next commit.
        ps.close();
        ProjectSpace recovered = ProjectSpace.recover(dir, bookBaseProject());
        assertFalse(recovered.hasPendingOperations());
        assertNull(recovered.commitToken(), "empty pending ⇒ no active token after recovery");
        recovered.close();
    }

    @Test
    void staleCommitIsRejected() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B"); // both based on v0

        recorderFor(a).setAttribute(book, "title", "A-title");
        assertTrue(a.commit(log).isCommitted()); // advances head to v1

        recorderFor(b).setAttribute(book, "subtitle", "B-sub");
        assertTrue(b.commit(log).isRejected(), "B's base is stale → rejected");
    }

    @Test
    void updateFastPathAppliesIncomingWhenNoPending() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B");

        recorderFor(a).setAttribute(book, "title", "from-A");
        a.commit(log);

        UpdateResult r = b.update(); // B has no pending → fast path
        assertEquals(UpdateResult.Status.UPDATED, r.status());
        assertEquals("from-A", b.projectSpace().project().element(book).getAttribute("title"));
        assertEquals(a.projectSpace().baseVersion(), b.projectSpace().baseVersion());
    }

    @Test
    void updateWithPendingReportsConflictUnderConservativeDetection() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B");

        recorderFor(a).setAttribute(book, "title", "from-A");
        a.commit(log);

        recorderFor(b).setAttribute(book, "title", "from-B"); // B has local pending
        UpdateResult r = b.update();
        assertTrue(r.isConflict(), "incoming + local pending → conflict (AlwaysConflictDetection)");
    }

    @Test
    void offlineReconcileUpdateThenCommit() {
        SynchronizationController a = checkout("A");
        SynchronizationController b = checkout("B");

        recorderFor(a).setAttribute(book, "title", "from-A");
        a.commit(log);

        // B was offline; on reconnect it updates (no pending yet) then makes new edits
        assertEquals(UpdateResult.Status.UPDATED, b.update().status());
        recorderFor(b).setAttribute(book, "subtitle", "from-B");
        assertTrue(b.commit(log).isCommitted());
        // final head reflects both A's and B's changes
        assertEquals("from-A", b.projectSpace().project().element(book).getAttribute("title"));
        assertEquals("from-B", b.projectSpace().project().element(book).getAttribute("subtitle"));
    }

    @Test
    void syncUpdatesAndCommitsUnderLock() {
        SynchronizationController a = checkout("A");
        recorderFor(a).setAttribute(book, "title", "via-sync");

        SyncResult result = a.sync(log);
        assertEquals(SyncResult.Status.SYNCED, result.status());
        assertFalse(a.projectSpace().hasPendingOperations());
    }

    @Test
    void plainCommitRejectedWhileAnotherClientHoldsSyncLock() {
        SynchronizationController b = checkout("B");
        recorderFor(b).setAttribute(book, "title", "from-B");

        // Simulate client A holding a sync lock on the project
        var token = server.acquireLock(P, "A");
        try {
            assertTrue(b.commit(log).isRejected(), "commit must be rejected while A holds the lock");
        } finally {
            server.releaseLock(P, token);
        }
        assertTrue(b.commit(log).isCommitted(), "commit succeeds once the lock is released");
    }
}
