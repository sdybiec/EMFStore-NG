package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    // ---- two holders, one file, different spellings: the half a green build cannot settle by passing ----

    /**
     * A holder that reached the log through a <b>redundant path segment</b> is still the same entry.
     *
     * <h2>Why this is the case that was missing</h2>
     * Every other test here opens both holders from one {@code Path} object, so they agree on the key by
     * construction and say nothing about whether {@code OpenPendingLogs.key} does any work. The defect this
     * guard exists for had two holders that reached one file by <em>different routes</em> — one from
     * {@code ProjectSpaceView.open}, one rebuilt from persisted workspace state — and a registry keyed on the
     * spelling would file those separately, find nothing, and let the rename through. That failure is
     * <b>silent</b>: a guard that never matches looks exactly like a guard with nothing to report.
     */
    @Test
    void aHolderThatReachedTheLogByARedundantPathIsStillFound(@TempDir Path dir) throws IOException {
        Path detour = Files.createDirectories(dir.resolve("nested")).resolve("..");

        FilePendingLog direct = new FilePendingLog(dir, true);
        FilePendingLog roundabout = new FilePendingLog(detour, true);
        try {
            assertThrows(PendingLogHeldElsewhereException.class,
                    () -> roundabout.rebase(batch("merged"), P, V1, null),
                    "`" + detour + "` and `" + dir + "` are the same directory. A key that kept the spelling "
                            + "would file these as two files and let the rename proceed over a held handle");
        } finally {
            direct.close();
            roundabout.close();
        }
    }

    /**
     * ...and one that reached it through a <b>symlink</b>, which no amount of {@code normalize()} collapses.
     *
     * <p>This is the case that pins {@code toRealPath} specifically rather than path normalisation: a redundant
     * {@code ..} is removed by either, a symlink only by the filesystem. Skipped — by <b>probe</b>, attempting
     * the link rather than reading an OS name — where links cannot be created, which on Windows is most
     * accounts without the privilege.
     */
    @Test
    void aHolderThatReachedTheLogThroughASymlinkIsStillFound(@TempDir Path dir) throws IOException {
        Path real = Files.createDirectories(dir.resolve("real"));
        Path link = dir.resolve("link");
        try {
            Files.createSymbolicLink(link, real);
        } catch (IOException | UnsupportedOperationException noLinksHere) {
            org.junit.jupiter.api.Assumptions.abort("this filesystem/account cannot create symlinks: "
                    + noLinksHere.getMessage());
            return;
        }

        FilePendingLog viaReal = new FilePendingLog(real, true);
        FilePendingLog viaLink = new FilePendingLog(link, true);
        try {
            assertThrows(PendingLogHeldElsewhereException.class,
                    () -> viaLink.rebase(batch("merged"), P, V1, null),
                    "a symlinked route reaches the same inode and the same NAME for a rename; only resolving the "
                            + "real path files them together, which is why the key is toRealPath and not normalize");
        } finally {
            viaReal.close();
            viaLink.close();
        }
    }

    /**
     * <b>Every spelling this filesystem calls the same file is filed as one registry entry.</b>
     *
     * <h2>Why this replaced a skipped case-variant test</h2>
     * The first version of this aborted unless the filesystem was case-insensitive, so it was dormant on Linux
     * and live on Windows. That made it useless for the thing it existed to answer: a Windows build that
     * <em>aborted</em> it and one that <em>passed</em> it both report green, and there is no way to tell them
     * apart from the outside. A guard whose green is ambiguous about whether it ran is the same failure as a
     * guard that does not run — this file has a whole class of those recorded above it.
     *
     * <p>So it enumerates instead. Every candidate spelling is offered to {@link Files#isSameFile}, which is the
     * filesystem's own answer rather than an inference from the OS name, and the ones it accepts are the ones
     * checked. On Linux that is the {@code ..} route; on Windows it is that <em>and</em> the case variant,
     * because NTFS says {@code CASE} and {@code case} are one directory. The claim a green run makes is
     * therefore machine-relative and exact: <b>on this machine, the registry agreed with the filesystem about
     * file identity for every spelling the filesystem admits.</b>
     *
     * <p>The non-empty floor is what keeps that from being vacuous. If the enumeration ever finds nothing — a
     * candidate stops resolving, a future refactor drops the list — the test fails rather than passing over an
     * empty loop, which is exactly how the skipped version would have degraded silently.
     */
    @Test
    void everySpellingTheFilesystemCallsOneFileIsFiledAsOneEntry(@TempDir Path dir) throws IOException {
        Path canonical = Files.createDirectories(dir.resolve("case"));

        List<Path> sameFile = new ArrayList<>();
        for (Path candidate : List.of(dir.resolve("CASE"), canonical.resolve("..").resolve("case"))) {
            try {
                if (Files.isSameFile(canonical, candidate)) {
                    sameFile.add(candidate);
                }
            } catch (IOException notThisOne) {
                // A spelling this filesystem does not resolve at all — on a case-sensitive one, `CASE`. Not a
                // failure: the list is candidates, and the filesystem decides which are real.
            }
        }

        assertFalse(sameFile.isEmpty(),
                "no candidate spelling resolved to the same directory, so the loop below checks nothing. That is "
                        + "the vacuous-pass this test was rewritten to make impossible");

        // ...and the floor above is not enough on its own, which is the lesson this class keeps re-learning. On
        // Windows the `..` route alone satisfies "non-empty", so if `isSameFile` did NOT admit the case variant
        // the loop would quietly check one spelling and pass — green, and covering the one platform-specific
        // case it exists for. `Files.exists` is the independent signal: a directory that answers to `CASE` when
        // it was created as `case` is a case-insensitive filesystem saying so, and on one of those the variant
        // MUST have been filed as the same file.
        Path shouted = dir.resolve("CASE");
        if (Files.exists(shouted)) {
            assertTrue(sameFile.contains(shouted),
                    "this filesystem answers to `CASE` for a directory created as `case`, so it is case-"
                            + "insensitive — and then isSameFile must agree, or this test is checking the "
                            + "redundant-segment route only and calling that Windows coverage");
        }

        for (Path spelling : sameFile) {
            FilePendingLog canonicalHolder = new FilePendingLog(canonical, true);
            FilePendingLog otherSpelling = new FilePendingLog(spelling, true);
            try {
                assertThrows(PendingLogHeldElsewhereException.class,
                        () -> otherSpelling.rebase(batch("merged"), P, V1, null),
                        "`" + spelling + "` and `" + canonical + "` are ONE file by this filesystem's own answer, "
                                + "so a rename over it is refused by the OS whichever way the other holder spelled "
                                + "it. A registry that disagreed would go quiet and let the rename through — the "
                                + "silent half of this defect, and on Windows the case variant is how it arrives");
            } finally {
                canonicalHolder.close();
                otherSpelling.close();
            }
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
