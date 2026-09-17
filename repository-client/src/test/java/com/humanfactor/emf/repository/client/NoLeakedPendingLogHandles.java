package com.humanfactor.emf.repository.client;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * <b>A test may not finish holding a durable log it opened.</b> Registered for every test in this module and in
 * {@code repository-integration-tests} through service-loader auto-detection, so the rule needs no annotation and
 * cannot be forgotten on a new test.
 *
 * <h2>Why this is a build failure and not a lint</h2>
 * Renaming a replacement over a file another handle still holds is free on POSIX and an
 * {@code AccessDeniedException} on Windows. {@code FilePendingLog.rebase} does exactly that rename, and since
 * {@code ProjectSpace.confirmCommitted} collapsed to a single rebase it happens on <em>every commit
 * confirmation</em>. So a leaked handle is not untidiness — it is a Windows build failure that Linux cannot feel,
 * reported from production code, on someone else's machine, days later.
 *
 * <p>The class has now been found three times. Each round fixed the leaking sites that happened to be followed by
 * a rename, because those were the only ones that turned red — nine sites across four files, found in three
 * batches. <b>A rule that holds at the end of every test finds all of them at once</b>, including the ones whose
 * test does not currently commit and would start failing the day someone adds a commit to it.
 *
 * <h2>What it asserts, and why the baseline is taken first</h2>
 * Handles are snapshotted before the test and again after, and only <b>newly opened</b> ones are reported. Without
 * the baseline a single leak fails every test that runs after it, and the first honest report is buried in a
 * hundred false ones — the same smear that made a raw probe read 323 leaks where there were 95.
 *
 * <p>Only {@code pending.log} is watched, not every file. The rule is about the log a rename replaces; widening it
 * to all descriptors would sweep in sockets, jars and JDBC connections, and a guard that fails for reasons other
 * than the one it is named for is a guard people switch off.
 *
 * <h2>What it cannot say</h2>
 * A handle closed before the test ends but held <em>across</em> an intervening rename is invisible here, and that
 * is the shape which actually failed in {@code PendingDeleteCommitRegressionTest}: both spaces were open across
 * the commit and neither was open at the end. This rule catches that case only because the same test also ended
 * holding one. <b>An end-of-test rule cannot see a mid-test overlap</b>, and no version of this extension will.
 * Recorded because the stronger-sounding guard — "never two handles on one file" — was proposed first and would
 * have caught neither of the two failures that prompted all this.
 *
 * <p>That gap is now closed elsewhere and this rule is unchanged by it: {@code FilePendingLog} asserts at the
 * rename itself, in production code, so the overlap is refused when it happens rather than looked for afterwards
 * (see {@code OpenPendingLogs} and {@code RenamingOverAHeldPendingLogIsRefusedTest}). The two are worth keeping
 * apart — that one fires only on a directory something renames into, while this one holds for every test,
 * including the ones that do not commit today and would start failing the day someone adds a commit to them.
 *
 * <p>Inert off Linux, where {@code /proc/self/fd} does not exist: there a leaked handle is not something to
 * detect, it is something that has already thrown.
 */
public final class NoLeakedPendingLogHandles implements BeforeEachCallback, AfterEachCallback {

    private static final ExtensionContext.Namespace NS =
            ExtensionContext.Namespace.create(NoLeakedPendingLogHandles.class);
    private static final String BEFORE = "handles-before";

    /** The file a rebase renames over. Watching this one name is what keeps the rule about its own subject. */
    private static final String WATCHED = "pending.log";

    @Override
    public void beforeEach(ExtensionContext context) {
        context.getStore(NS).put(BEFORE, snapshot());
    }

    @Override
    public void afterEach(ExtensionContext context) {
        @SuppressWarnings("unchecked")
        Set<String> before = (Set<String>) context.getStore(NS).get(BEFORE);
        if (before == null) {
            return;
        }
        assertNothingOpenedSince(before, context.getDisplayName());
    }

    /**
     * The baseline half of the rule, exposed so the rule itself can be falsified without stubbing JUnit's
     * {@code ExtensionContext} — a stub large enough to get wrong, in a test whose whole purpose is to be right
     * about what the rule does.
     */
    static Set<String> snapshot() {
        return live();
    }

    /** The deciding half: fails when a {@code pending.log} open now was not open at {@code before}. */
    static void assertNothingOpenedSince(Set<String> before, String what) {
        List<String> opened = new ArrayList<>(live());
        opened.removeAll(before);
        if (opened.isEmpty()) {
            return;
        }
        throw new AssertionError(what + " finished holding " + opened.size()
                + " pending-log handle(s) it opened: " + opened
                + ".\nThis costs nothing on Linux, where renaming over an open file succeeds. On Windows the next "
                + "commit fails with AccessDeniedException out of FilePendingLog.rebase, because that rename "
                + "replaces the very file this handle is on — and every commit confirmation now takes that path.\n"
                + "Close what the test opened: ProjectSpace.close(), or WorkspaceSdk.close() for a space the SDK "
                + "holds. If the test models a RESTART, close the pre-restart session: a process that dies has "
                + "its handles released by the OS, so leaving it open models a crash no real client can have.");
    }

    /**
     * Every {@code pending.log} this JVM currently has open, by path.
     *
     * <p>Unlinked files are excluded. Linux renders them as {@code <path> (deleted)}, and a handle on a file that
     * no longer has a name cannot refuse anyone's rename — counting them would fail tests for a leak that can no
     * longer do harm, which is how the first raw probe reported three times the real number.
     */
    private static Set<String> live() {
        Path fds = Path.of("/proc/self/fd");
        if (!Files.isDirectory(fds)) {
            return Set.of(); // not Linux: nothing to detect, and nothing this rule can say
        }
        Set<String> held = new LinkedHashSet<>();
        try (Stream<Path> entries = Files.list(fds)) {
            for (Path fd : (Iterable<Path>) entries::iterator) {
                String target;
                try {
                    target = Files.readSymbolicLink(fd).toString();
                } catch (IOException closedWhileWalking) {
                    continue; // by definition not still held
                }
                if (target.endsWith(WATCHED)) {
                    held.add(target);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read /proc/self/fd", e);
        }
        return held;
    }
}
