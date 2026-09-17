package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.condition.OS.WINDOWS;

import org.junit.jupiter.api.condition.DisabledOnOs;

/**
 * A test that leaves a file handle open is a Windows failure written on Linux, and this is where that gets caught.
 *
 * <h2>The report that started this, and why its diagnosis was wrong</h2>
 * A {@code mvn clean install} on Windows failed in {@code PowerLossDuringRewriteTest} with
 * {@code AccessDeniedException: ...pending.log.rewriting -> ...pending.log}, thrown from inside
 * {@code FilePendingLog.rewrite}. Every visible feature of that report says <em>path bug</em>: a Windows path in
 * the message, a temp directory, production code in the stack, and a suite that is green on Linux. It is not a
 * path bug. Nothing in it is about separators, drive letters or path construction, and no amount of cross-platform
 * path handling would have prevented a line of it.
 *
 * <p>It is a <b>handle lifetime</b> bug, and the platforms disagree about it silently. {@code rewrite} closes its
 * own handle before renaming the replacement over {@code pending.log} — deliberately and correctly. The test had
 * opened a <em>second</em> {@code ProjectSpace} on the same directory, through a read-only helper, and never
 * closed it. On Linux renaming over a file someone holds open is legal, so the leak had no effect and no symptom.
 * On Windows the same rename is refused.
 *
 * <h2>Why one fix was not the answer</h2>
 * Measured before fixing anything: <b>25 of 25</b> {@code ProjectSpace.recover} call sites in the test tree left
 * the recovered space open — every single one, across both modules. That is not an oversight in one test, it is a
 * convention that Linux never charged for. Fixing the one test Windows happened to reach would have left
 * twenty-four loaded, and the next report would have looked exactly as much like a path bug as this one did.
 *
 * <h2>What is asserted here, given the failure cannot happen here</h2>
 * The Windows exception is unreachable on this platform, so this asserts its <em>precondition</em>: after the work
 * is done, no handle remains open under the directory. That is the whole causal difference between the two
 * platforms, it is observable on Linux through {@code /proc/self/fd}, and it is checkable in microseconds without
 * instrumenting anything.
 */
@DisabledOnOs(value = WINDOWS, disabledReason =
        "the detector reads /proc/self/fd, which Windows does not have — and does not need: there a leaked handle "
                + "is not something to detect, it is something that has already thrown")
class OpenHandleHygieneTest {

    private final ModelElementId book = ModelElementId.fromString("book");

    /** A durable space with one recorded edit, exactly as the power-loss fixtures build one. */
    private ProjectSpace durableSpace(Path dir) {
        InMemoryProject project = new InMemoryProject();
        ProjectSpace space = new ProjectSpace("p1", project, VersionId.of("v1"));
        space.enableDurability(dir);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.create(ModelElement.create(book, "Book"));
        recorder.setAttribute(book, "title", "EMF");
        return space;
    }

    /** The detector must be able to answer at all, or every assertion below is vacuously true. */
    @Test
    void theDetectorCanSeeThisJvmsHandles(@TempDir Path dir) throws Exception {
        assertTrue(OpenHandles.detectable(),
                "/proc/self/fd is unreadable, so every open-handle assertion in this class silently passes");
        ProjectSpace space = durableSpace(dir);
        assertEquals(List.of(dir.resolve("pending.log").toAbsolutePath().toString()), OpenHandles.under(dir),
                "an open durable space should show exactly its pending.log — if this finds nothing, the detector "
                        + "is blind and proves nothing when it later finds nothing");
        space.close();
    }

    /**
     * Closing releases the handle. The other half of the detector's calibration: it must go quiet for the right
     * reason, not because it can never find anything.
     */
    @Test
    void closingASpaceReleasesItsHandle(@TempDir Path dir) throws Exception {
        ProjectSpace space = durableSpace(dir);
        space.close();
        OpenHandles.assertNoneUnder(dir, "a closed ProjectSpace");
    }

    /**
     * The exact shape that failed on Windows: a recovery opened alongside a live space, then a rewrite.
     *
     * <p>This is the test the reported failure needed. It passes on Linux either way — the rewrite succeeds
     * whether or not the second handle is held — so it asserts the handle, which is the thing that differs. With
     * the {@code close()} removed it fails here immediately, naming the leak, instead of six days later on
     * somebody else's machine as an {@code AccessDeniedException} in production code.
     */
    @Test
    void aRecoveryOpenedBesideALiveSpaceIsClosedBeforeTheNextRewrite(@TempDir Path dir) throws Exception {
        ProjectSpace space = durableSpace(dir);

        // The read-only peek that caused this: recovery opens its own handle on the same pending.log.
        ProjectSpace recovered = ProjectSpace.recover(dir, new InMemoryProject());
        assertEquals("EMF", String.valueOf(((InMemoryProject) recovered.project()).element(book).getAttribute("title")));
        recovered.close(); // the line whose absence was a Windows-only failure

        // The rewrite that Windows refused: it renames a replacement over the file the leaked handle was on.
        space.canonizePending();

        space.close();
        OpenHandles.assertNoneUnder(dir, "a recovery peek beside a live space, after a rewrite");
    }

    /**
     * <b>The universal rule itself is falsifiable.</b> {@link NoLeakedPendingLogHandles} runs after every test in
     * this module and in the integration tests, so its failure mode has to be provable on demand rather than
     * observed only when somebody writes a leak by accident.
     *
     * <p>Driven directly rather than by leaking inside a real test, because a test that leaked to prove the point
     * would be failed by the very extension it is demonstrating — and the assertion would then be about which of
     * the two fired first.
     */
    @Test
    void theUniversalRuleReportsAHandleOpenedDuringATest(@TempDir Path dir) throws Exception {
        java.util.Set<String> before = NoLeakedPendingLogHandles.snapshot();
        ProjectSpace leaked = durableSpace(dir); // opens pending.log and never closes it

        AssertionError reported = assertThrows(AssertionError.class,
                () -> NoLeakedPendingLogHandles.assertNothingOpenedSince(before, "a test that leaks"),
                "the rule did not report a handle opened during the test, so it cannot catch the defect it "
                        + "exists for and every green it produces is vacuous");
        assertTrue(reported.getMessage().contains("pending.log"),
                "the report must name the file being held: " + reported.getMessage());
        assertTrue(reported.getMessage().contains("AccessDeniedException"),
                "and why it matters, or the next reader deletes the rule as pedantry: " + reported.getMessage());

        leaked.close();
    }

    /**
     * ...and stays quiet for a handle that was already open when the test began. Without this the rule would be
     * satisfied by reporting everything, and one leak would fail every test that ran after it.
     */
    @Test
    void theUniversalRuleIgnoresAHandleItDidNotSeeOpen(@TempDir Path dir) throws Exception {
        ProjectSpace opened = durableSpace(dir); // already held before the "test" starts
        java.util.Set<String> before = NoLeakedPendingLogHandles.snapshot();

        // Must not throw: this "test" opened nothing, and the inherited handle is in the baseline.
        NoLeakedPendingLogHandles.assertNothingOpenedSince(before, "a test that inherits someone else's leak");

        opened.close();
    }

    /**
     * The detector reports a leak rather than shrugging. Without this, {@link OpenHandles#assertNoneUnder} could
     * be a no-op and every use of it above would still pass.
     */
    @Test
    void anUnclosedRecoveryIsReportedAsALeak(@TempDir Path dir) throws Exception {
        ProjectSpace space = durableSpace(dir);
        ProjectSpace leaked = ProjectSpace.recover(dir, new InMemoryProject());

        AssertionError reported = assertThrows(AssertionError.class,
                () -> OpenHandles.assertNoneUnder(dir, "an unclosed recovery"),
                "the detector did not report a space that is provably still open, so it cannot catch the defect "
                        + "it exists for");
        assertTrue(reported.getMessage().contains("pending.log"),
                "the report must name the file being held, since the reader's next question is which one: "
                        + reported.getMessage());
        assertTrue(reported.getMessage().contains("Windows"),
                "the report must say why a leak matters, or it reads as pedantry on the platform where it costs "
                        + "nothing: " + reported.getMessage());

        leaked.close();
        space.close();
    }
}
