package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A pending log may not be renamed over while another handle in this process still holds it</b> — the mid-test
 * overlap, asserted at the rename itself.
 *
 * <h2>The gap this closes, and why the other two guards could not</h2>
 * {@code NoLeakedPendingLogHandles} is an end-of-test rule, and the overlap that actually failed on Windows in
 * {@code PendingDeleteCommitRegressionTest} was transient: two spaces open across one commit, neither open when the
 * test finished. {@code OpenHandleHygieneTest} reads {@code /proc/self/fd}, so it is inert on the only platform
 * where the rename is refused. Both were written after the class had already been found twice, and neither would
 * have caught the instance that prompted the third round.
 *
 * <p>This one is in production code, so it holds on every platform, in the field, and in a test that never opens a
 * descriptor of its own.
 *
 * <h2>What is asserted in both directions</h2>
 * A guard that refuses is only worth something next to the same sequence it must allow, so every refusal below has
 * its permitted twin: the second space closed first, the single-holder path, and a directory reopened many times.
 * Without those, "the rename is refused" is equally true of a guard that refuses every rename there is.
 */
class RenamingOverAHeldPendingLogIsRefusedTest {

    private static final String P = "proj";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final VersionId V1 = VersionId.of("v1");

    private static List<AbstractOperation> batch(String value) {
        return List.of(new AttributeOperation(BOOK, "title", null, value));
    }

    private static InMemoryProject seed() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return project;
    }

    // ---- the rename that failed on Windows: rebase ----

    @Test
    void aRebaseIsRefusedWhileAnotherHandleHoldsTheSameLog(@TempDir Path dir) {
        FilePendingLog first = new FilePendingLog(dir, true);
        FilePendingLog second = new FilePendingLog(dir, true);
        try {
            PendingLogHeldElsewhereException refused = assertThrows(PendingLogHeldElsewhereException.class,
                    () -> second.rebase(batch("merged"), P, V1, null),
                    "this rename replaces a file `first` is still on. Windows refuses it with AccessDeniedException "
                            + "and Linux performs it, unlinking the file `first` writes into — so on the platform "
                            + "this was developed on the defect is a silent divergence, not a failure");
            assertEquals(dir.resolve("pending.log").toRealPath(), refused.log(),
                    "the exception names the log that could not be replaced");
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        } finally {
            first.close();
            second.close();
        }
    }

    /**
     * The permitted twin, and without it the test above is satisfied by a guard that refuses every rebase. Same
     * directory, same batch, same two logs — the first one closed before the second rebases.
     */
    @Test
    void theSameRebaseSucceedsOnceTheOtherHandleIsClosed(@TempDir Path dir) {
        FilePendingLog first = new FilePendingLog(dir, true);
        first.close();

        FilePendingLog second = new FilePendingLog(dir, true);
        try {
            assertDoesNotThrow(() -> second.rebase(batch("merged"), P, V1, null),
                    "closing the other holder is the whole fix; if this still refused, the guard would be a ban on "
                            + "rebasing rather than a rule about handles");
            assertEquals(batch("merged"), second.readAll(), "and the rebase actually happened");
        } finally {
            second.close();
        }
    }

    // ---- the other rename site, which has never failed and is one line from the one that did ----

    @Test
    void aRewriteIsRefusedOnTheSameTerms(@TempDir Path dir) {
        FilePendingLog first = new FilePendingLog(dir, true);
        FilePendingLog second = new FilePendingLog(dir, true);
        try {
            assertThrows(PendingLogHeldElsewhereException.class, () -> second.rewrite(batch("rewritten")),
                    "rewrite renames over the live log exactly as rebase does. Only rebase has been seen to fail, "
                            + "because confirmCommitted routes every commit through it — which is a fact about "
                            + "traffic, not about the two call sites");
        } finally {
            first.close();
            second.close();
        }
    }

    @Test
    void anOrdinaryRewriteByTheOnlyHolderIsUnaffected(@TempDir Path dir) {
        FilePendingLog only = new FilePendingLog(dir, true);
        try {
            assertDoesNotThrow(() -> only.rewrite(batch("first")));
            assertDoesNotThrow(() -> only.rewrite(batch("second")), "and again: the check is not one-shot");
            assertEquals(batch("second"), only.readAll());
        } finally {
            only.close();
        }
    }

    // ---- the diagnosis, which is the expensive half ----

    @Test
    void theCauseNamesWhereTheOtherHandleWasOpened(@TempDir Path dir) {
        FilePendingLog first = openTheOtherHandle(dir);
        FilePendingLog second = new FilePendingLog(dir, true);
        try {
            PendingLogHeldElsewhereException refused = assertThrows(PendingLogHeldElsewhereException.class,
                    () -> second.rebase(batch("merged"), P, V1, null));

            Throwable openedAt = refused.getCause();
            assertNotNull(openedAt, "without the opening stack this reports where the rename is, which is the one "
                    + "thing nobody needed to be told — three rounds of this class were spent finding the handle");
            String trace = stackOf(openedAt);
            assertTrue(trace.contains("openTheOtherHandle"),
                    "the cause must lead to the site that opened the surviving handle, not to the rename:\n"
                            + trace);
        } finally {
            first.close();
            second.close();
        }
    }

    /** A distinctly named frame, so the assertion above is about the stack's content and not its existence. */
    private static FilePendingLog openTheOtherHandle(Path dir) {
        return new FilePendingLog(dir, true);
    }

    private static String stackOf(Throwable t) {
        java.io.StringWriter out = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(out));
        return out.toString();
    }

    // ---- the registry itself ----

    @Test
    void closingReleasesTheRegistrationSoTheDirectoryCanBeReopenedIndefinitely(@TempDir Path dir) {
        for (int i = 0; i < 25; i++) {
            FilePendingLog log = new FilePendingLog(dir, true);
            log.rewrite(batch("round " + i));
            log.close();
        }
        assertEquals(0, OpenPendingLogs.heldCount(dir.resolve("pending.log")),
                "an entry that outlived its handle would refuse every later rename with a stack pointing at "
                        + "something already closed — a guard nobody could satisfy");

        FilePendingLog after = new FilePendingLog(dir, true);
        try {
            assertDoesNotThrow(() -> after.rewrite(batch("after")));
        } finally {
            after.close();
        }
    }

    @Test
    void aRefusedRebaseLeavesTheSpaceUsableRatherThanHoldingAClosedChannel(@TempDir Path dir) {
        FilePendingLog first = new FilePendingLog(dir, true);
        FilePendingLog second = new FilePendingLog(dir, true);
        try {
            second.rewrite(batch("before"));
        } catch (PendingLogHeldElsewhereException expected) {
            // the rewrite is refused too; what matters is the state it leaves behind
        }
        try {
            assertThrows(PendingLogHeldElsewhereException.class, () -> second.rebase(batch("merged"), P, V1, null));
            first.close();
            assertDoesNotThrow(() -> second.append(new AttributeOperation(BOOK, "title", null, "still working")),
                    "the handle is released a line before the check purely to make the rename possible. Left "
                            + "closed on the refusal path, the next append fails with a ClosedChannelException "
                            + "naming nothing, and the diagnosis this exception carries is buried under it");
        } finally {
            first.close();
            second.close();
        }
    }

    // ---- the shape the defect actually arrived in ----

    /**
     * Two {@code ProjectSpace}s on one workspace directory, which is how every instance of this class has reached
     * production code: a space materialized into a directory another space was never closed out of.
     */
    @Test
    void asecondSpaceMaterializedIntoADirectoryTheFirstStillHoldsIsRefused(@TempDir Path dir) {
        ProjectSpace first = new ProjectSpace("p1", seed(), V1);
        first.enableDurability(dir);
        try {
            ProjectSpace second = new ProjectSpace("p1", seed(), V1);
            assertThrows(PendingLogHeldElsewhereException.class, () -> second.enableDurability(dir),
                    "enabling durability writes the batch through a rename, and `first` is still on that file. "
                            + "This is the PendingDeleteCommitRegressionTest shape: the overlap exists only across "
                            + "the rename, so no end-of-test rule can see it");
            second.close();
        } finally {
            first.close();
        }
    }

    @Test
    void andIsAllowedOnceTheFirstSpaceIsClosed(@TempDir Path dir) {
        ProjectSpace first = new ProjectSpace("p1", seed(), V1);
        first.enableDurability(dir);
        first.close(); // what a restart IS: the session being restarted from ends

        ProjectSpace second = new ProjectSpace("p1", seed(), V1);
        try {
            assertDoesNotThrow(() -> second.enableDurability(dir),
                    "closing the pre-restart session is the fix applied at all nine sites; it has to keep working");
        } finally {
            second.close();
        }
    }
}
