package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.AlwaysConflictDetection;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.PowerLossLog;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A rebase replaces the pending log, and a power loss inside that replacement must not lose the work.
 *
 * <h2>The window this was written against</h2>
 * {@code SynchronizationController.update(policy)} rebases a divergent client onto head, and its last act used to
 * swap the pending batch for the merged re-expression of it like this:
 *
 * <pre>
 *   projectSpace.clearPending();                                   // durable: the log is emptied
 *   for (AbstractOperation op : result.mergedPending()) {
 *       projectSpace.record(op);                                   // durable: one append each
 *   }
 *   projectSpace.setBaseVersion(head);                             // durable: the header moves
 * </pre>
 *
 * <p>That is the truncate-then-rebuild shape {@link com.humanfactor.emf.repository.client.PendingLog#rewrite}
 * exists to eliminate — reintroduced as three separate calls on {@code ProjectSpace} rather than one, so the
 * atomic seam never saw it. Between the clear and the last record the durable log held <em>less</em> than either
 * the old batch or the new one, and at the very first instant it held nothing at all.
 *
 * <h2>Why the loss was total and unrecoverable</h2>
 * A rebase is the moment a client's work is at its most exposed: the batch is uncommitted, so the server does not
 * have it, and the header still names the old base, so recovery replays whatever the log holds onto the pre-rebase
 * snapshot. An empty log meant the client came back having lost every local edit it had accumulated — silently,
 * because the resulting state is perfectly self-consistent and converges with everybody else.
 *
 * <p>Found by the torture harness's power-cut axis rather than by reading, which is the point of that axis: the
 * commit path had been audited and fixed, and this was the same shape one call away from it, on the branch a
 * commit takes when someone else got there first.
 *
 * <h2>What the code does now, and why this test still earns its seconds</h2>
 * The swap is one {@code PendingLog.rebase} — batch and base version together, indivisibly, because a later
 * finding showed that making only the <em>batch</em> atomic still left the two paired wrong
 * ({@code RebasePairsBatchWithBaseTest} pins that half). This test pins the half it was written for: whatever
 * shape the swap takes, no crash point inside it may leave the client with less work than it had. Reintroducing
 * the loop above is what it is replayed against.
 */
class PowerLossDuringRebaseTest {

    private static final String P = "proj";

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId shelf = ModelElementId.fromString("shelf");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "msg");

    private RepositoryService server;

    @BeforeEach
    void setUp() {
        server = new RepositoryService(new InMemoryPersistenceProvider());
        server.share(P, baseProject(), log);
    }

    /**
     * At no crash point in the rebase does the client lose the offline work it was rebasing.
     *
     * <p>Parameterised over the crash point rather than pinned to one: the whole question is which half-done state
     * the swap can leave behind, and the sequence is a clear plus one append per merged operation plus a header
     * write, so a test fixed at a single write would stop covering the others as soon as the merge produced a
     * different number of operations. It walks up until the fault stops firing, so the length is discovered.
     */
    @Test
    void noCrashPointInARebaseLosesTheWorkBeingRebased(@TempDir Path root) {
        for (int crashAt = 1; crashAt <= 8; crashAt++) {
            Path dir = root.resolve("crash-after-" + crashAt);

            // The offline client: one durable, uncommitted edit. The server does not have it and nothing else does.
            CheckoutResult co = server.checkout(P);
            VersionId base = co.version();
            ProjectSpace space = new ProjectSpace(P, co.project(), base);
            PowerLossLog powerLoss = PowerLossLog.overFilesystem(dir, true);
            space.enableDurability(powerLoss);
            ApiChangeRecorder recorder = new ApiChangeRecorder();
            recorder.install(space);
            recorder.setAttribute(book, "title", "mine");

            // Someone else commits, so the offline client's base is stale and its next sync must rebase.
            advanceHeadFromAnotherClient("theirs-" + crashAt);

            SynchronizationController sync = new SynchronizationController(server, space, "trunk",
                    new AlwaysConflictDetection(), "offline");
            powerLoss.arm(crashAt);
            try {
                sync.update(new PreferLocalPolicy());
            } catch (PowerLossLog.PowerLoss expected) {
                // the point of the run
            }
            // Closed at the cut, not at the end of the loop body: the `break` below leaves by another door, and
            // a close placed after it is skipped on exactly that path.
            space.close();
            if (!powerLoss.lost()) {
                assertTrue(crashAt > 1, "a rebase must make at least one durable write");
                break; // past the end of the sequence; every reachable crash point has been covered
            }

            ProjectSpace recovered = ProjectSpace.recover(dir, snapshotFor(recoveredBase(dir)));
            assertEquals("mine", model(recovered).element(book).getAttribute("title"),
                    "power lost after durable write " + crashAt + " of the rebase: the client's uncommitted edit "
                            + "is gone. A swap that empties the durable log and appends the merged batch back one "
                            + "record at a time leaves a log holding neither the old batch nor the new one — and "
                            + "because the batch was uncommitted, the server has no copy to restore it from. The "
                            + "recovered state is self-consistent and converges with everyone else, so nothing "
                            + "downstream can notice the work is missing.");
            recovered.close();
        }
    }

    /** Anti-vacuity: the fault must actually be reachable inside the rebase, or the loop above proves nothing. */
    @Test
    void theRebaseReallyDoesMakeDurableWrites(@TempDir Path dir) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace space = new ProjectSpace(P, co.project(), co.version());
        PowerLossLog powerLoss = PowerLossLog.overFilesystem(dir, true);
        space.enableDurability(powerLoss);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.setAttribute(book, "title", "mine");
        advanceHeadFromAnotherClient("theirs");

        SynchronizationController sync = new SynchronizationController(server, space, "trunk",
                new AlwaysConflictDetection(), "offline");
        powerLoss.arm(1);
        try {
            sync.update(new PreferLocalPolicy());
        } catch (PowerLossLog.PowerLoss expected) {
            // expected
        }
        assertTrue(powerLoss.lost(),
                "the rebase made no durable write at all, so every crash point above is unreachable and the test "
                        + "above is vacuous");
        space.close();
    }

    /**
     * A second client commits an unrelated edit, moving the head so the first client has to rebase.
     *
     * <p>{@code value} differs per call because the recorder records nothing for a set to the value already there,
     * and a commit of nothing does not move the head — which would silently turn a later iteration into a run with
     * no rebase in it at all.
     */
    private void advanceHeadFromAnotherClient(String value) {
        CheckoutResult co = server.checkout(P);
        ProjectSpace other = new ProjectSpace(P, co.project(), co.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(other);
        recorder.setAttribute(shelf, "label", value);
        assertTrue(new SynchronizationController(server, other, "trunk",
                new AlwaysConflictDetection(), "other").commit(log).isCommitted());
        other.close();
    }

    /** The base version recorded in the durable header — what a real recovery would fetch a snapshot for. */
    private VersionId recoveredBase(Path dir) {
        PowerLossLog reader = PowerLossLog.overFilesystem(dir, true);
        try {
            return reader.readHeader().baseVersion();
        } finally {
            reader.close();
        }
    }

    /** The snapshot the server would return for {@code version} — taken from the server, so it is the real one. */
    private InMemoryProject snapshotFor(VersionId version) {
        return (InMemoryProject) server.checkoutVersion(P, version).project();
    }

    private InMemoryProject baseProject() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(book, "Book"));
        project.addElement(ModelElement.create(shelf, "Shelf"));
        return project;
    }

    private InMemoryProject model(ProjectSpace space) {
        return (InMemoryProject) space.project();
    }
}
