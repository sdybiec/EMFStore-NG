package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The header and the log describe one state, and a power loss between them must not produce a third.
 *
 * <h2>The window</h2>
 * A confirmed commit updates two things: the base version, in the header sidecar, and the pending batch, in the
 * log. {@code SynchronizationController.doCommit} writes them in that order —
 *
 * <pre>
 *   projectSpace.setBaseVersion(created.id());   // header: the NEW version
 *   projectSpace.clearCommitted(committed);      // log: drop the operations that version contains
 * </pre>
 *
 * — and the ordering is deliberate and documented: while the pending batch is still on disk the commit token
 * stays with it, so a retry after a restart deduplicates server-side instead of committing twice. That argument
 * is about the <em>server's</em> history and it holds.
 *
 * <p>It says nothing about the local model. Between those two writes the durable state claims a base version that
 * already contains the operations the log still holds, and recovery replays the log onto the base version's
 * snapshot. This measures what that produces.
 */
class PowerLossBetweenHeaderAndLogTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId alice = ModelElementId.fromString("alice");

    /**
     * A power loss at <em>any</em> durable write of the confirmed-commit transition leaves a model the server
     * could have produced.
     *
     * <p>Parameterised over the crash point rather than fixed at one, because the whole question is which
     * half-done state is reachable, and a test pinned to a single write would stop covering the others the moment
     * the transition gained or lost one. It walks up until the fault stops firing, so the sequence length is
     * discovered rather than asserted.
     */
    @Test
    void noCrashPointInTheConfirmedCommitTransitionDuplicatesTheCommittedEdit(@TempDir Path dir) throws Exception {
        for (int crashAt = 1; crashAt <= 6; crashAt++) {
            Path attempt = dir.resolve("crash-after-" + crashAt);
            InMemoryProject working = new InMemoryProject();
            working.addElement(ModelElement.create(book, "Book"));
            working.addElement(ModelElement.create(alice, "Writer"));
            ProjectSpace space = new ProjectSpace("p1", working, VersionId.of("v1"));
            PowerLossLog log = new PowerLossLog(new FilePendingLog(attempt, true));
            space.enableDurability(log);

            ApiChangeRecorder recorder = new ApiChangeRecorder();
            recorder.install(space);
            recorder.addToReference(book, "authors", 0, List.of(alice));
            int committed = space.pendingOperations().size();

            log.arm(crashAt);
            try {
                space.confirmCommitted(VersionId.of("v2"), committed);
            } catch (PowerLossLog.PowerLoss expected) {
                // the point of the run
            }
            // The crashed client's handle, released here rather than at the end of the loop body: the `break`
            // below leaves by another door, and a close placed after it is skipped on exactly that path.
            space.close();
            if (!log.lost()) {
                assertTrue(crashAt > 1, "the transition must make at least one durable write");
                break; // past the end of the sequence; every reachable crash point has been covered
            }

            VersionId base = recoveredBase(attempt);
            ProjectSpace recovered = ProjectSpace.recover(attempt, snapshotFor(base));
            List<ModelElementId> authors = model(recovered).element(book).references("authors");

            // The assertion is not "up to date" — coming back BEHIND is fine and is what the sync protocol is
            // for. It is "a state the server could have produced": the edit is either absent (still at v1, the
            // next update brings it back) or present once (at v2). Twice is the state no version has, which
            // nothing repairs, because the pending log is correct and only the materialized model is wrong.
            assertTrue(authors.equals(List.of()) || authors.equals(List.of(alice)),
                    "power lost after durable write " + crashAt + " of the confirmed-commit transition, "
                            + "recovering at base " + base + ": authors came back as " + authors + ". Advancing "
                            + "the base before trimming the log leaves a header naming a version whose snapshot "
                            + "already contains the batch while the log still holds the operations that produced "
                            + "it, and recovery replays them onto that snapshot — so the edit lands twice and "
                            + "survives to the next full checkout.");
            recovered.close();
        }
    }


    /**
     * The same guarantee through {@code SynchronizationController.commit}, which is what actually runs it.
     *
     * <h2>Why this is not a duplicate of the test above</h2>
     * That one drives {@link ProjectSpace#confirmCommitted} and proves the transition is ordered safely. It says
     * nothing about whether the commit path <em>uses</em> it — and measured, it did not: inlining the two steps
     * back into {@code doCommit} in the old order left every other test in this module green. The ordering being
     * correct in one place and unused in another is exactly the shape of a fix that looks applied and is not.
     *
     * <p>The server here is a fake because the endpoint needs five methods and a real one needs a module this
     * tier deliberately cannot depend on. It confirms the commit and nothing else; the fault fires afterwards,
     * in the client's own durable writes, which is the whole subject.
     */
    @Test
    void aCommitThatLosesPowerAfterTheServerConfirmsDoesNotDuplicateTheEdit(@TempDir Path dir) {
        for (int crashAt = 1; crashAt <= 6; crashAt++) {
            Path attempt = dir.resolve("commit-crash-after-" + crashAt);
            InMemoryProject working = new InMemoryProject();
            working.addElement(ModelElement.create(book, "Book"));
            working.addElement(ModelElement.create(alice, "Writer"));
            ProjectSpace space = new ProjectSpace("p1", working, VersionId.of("v1"));
            PowerLossLog log = new PowerLossLog(new FilePendingLog(attempt, true));
            space.enableDurability(log);

            ApiChangeRecorder recorder = new ApiChangeRecorder();
            recorder.install(space);
            recorder.addToReference(book, "authors", 0, List.of(alice));

            SynchronizationController controller = new SynchronizationController(confirmingServer(), space);
            log.arm(crashAt);
            try {
                controller.commit(new LogMessage("alice", java.time.Instant.EPOCH, "add author"));
            } catch (PowerLossLog.PowerLoss expected) {
                // the point of the run
            }
            // The crashed client's handle, released here rather than at the end of the loop body: the `break`
            // below leaves by another door, and a close placed after it is skipped on exactly that path.
            space.close();
            if (!log.lost()) {
                break; // past the end of the client's durable writes for a commit
            }

            VersionId base = recoveredBase(attempt);
            ProjectSpace recovered = ProjectSpace.recover(attempt, snapshotFor(base));
            List<ModelElementId> authors = model(recovered).element(book).references("authors");
            assertTrue(authors.equals(List.of()) || authors.equals(List.of(alice)),
                    "commit() lost power after durable write " + crashAt + ", recovering at base " + base
                            + ": authors came back as " + authors + ". The server confirmed the version, so the "
                            + "only question is which half-done local state is reachable — and duplicating the "
                            + "edit is the one no version has and nothing repairs.");
            recovered.close();
        }
    }

    /** A server that accepts any commit as {@code v2}; the client's own durable writes are what is under test. */
    private com.humanfactor.emf.repository.api.RepositoryEndpoint confirmingServer() {
        return new com.humanfactor.emf.repository.api.RepositoryEndpoint() {
            @Override
            public com.humanfactor.emf.repository.version.Version commit(
                    String projectId, String branch, VersionId expectedBase,
                    com.humanfactor.emf.repository.change.ChangePackage changePackage,
                    LogMessage message, String owner) {
                return new com.humanfactor.emf.repository.version.Version(
                        VersionId.of("v2"), branch, 2, expectedBase, null, changePackage, null);
            }

            @Override
            public VersionId headOf(String projectId, String branch) {
                return VersionId.of("v2");
            }

            @Override
            public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
                return List.of();
            }

            @Override
            public com.humanfactor.emf.repository.api.LockToken acquireLock(String projectId, String owner) {
                throw new UnsupportedOperationException("not part of a commit");
            }

            @Override
            public void releaseLock(String projectId, com.humanfactor.emf.repository.api.LockToken token) {
                throw new UnsupportedOperationException("not part of a commit");
            }
        };
    }

    /** The base version recorded in the durable header, which is what a real recovery would fetch a snapshot for. */
    private VersionId recoveredBase(Path dir) {
        FilePendingLog reader = new FilePendingLog(dir, true);
        try {
            return reader.readHeader().baseVersion();
        } finally {
            reader.close();
        }
    }

    /** The snapshot the server would return for {@code version}: v1 without the edit, v2 with it. */
    private InMemoryProject snapshotFor(VersionId version) {
        InMemoryProject snapshot = new InMemoryProject();
        ModelElement element = ModelElement.create(book, "Book");
        snapshot.addElement(element);
        snapshot.addElement(ModelElement.create(alice, "Writer"));
        if (VersionId.of("v2").equals(version)) {
            element.references("authors").add(alice);
        }
        return snapshot;
    }

    private InMemoryProject model(ProjectSpace space) {
        return (InMemoryProject) space.project();
    }
}
