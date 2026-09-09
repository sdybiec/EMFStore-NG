package com.humanfactor.emf.repository.client;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Finds file handles this JVM still holds inside a directory — a Linux-side detector for a Windows-side failure.
 *
 * <h2>The asymmetry this exists to cancel</h2>
 * POSIX and Windows disagree about what you may do to an open file, and the disagreement is silent in exactly one
 * direction. On Linux a rename over an open file succeeds, a delete of an open file succeeds, and the handle keeps
 * working against the now-unlinked inode. On Windows both fail with {@code AccessDeniedException}. So a test that
 * opens something and never closes it is <b>invisible</b> where this code is developed and <b>fatal</b> where it is
 * run.
 *
 * <p>That asymmetry produced a real defect and hid it well. {@code FilePendingLog.rewrite} closes its own handle
 * before renaming the replacement over {@code pending.log} — correctly, and on purpose. But a test that had left a
 * <em>second</em> {@code ProjectSpace} open on the same directory still held the target open, so the rename was
 * refused on Windows and nowhere else. The stack pointed at production code, in a temp directory, on a platform
 * with no failing assertion to read: everything about the report says "path bug" and none of it is.
 *
 * <p>Measured when this was written: <b>25 of 25</b> {@code ProjectSpace.recover} call sites across the test tree
 * left the recovered space open. Not one closed. That is not a slip in one test — it is a convention, repeated
 * everywhere, that only one platform ever objected to. A helper alone would not have fixed it, because a helper
 * only reaches the tests that call it; this reaches the ones that do not.
 *
 * <h2>How it looks, and what it cannot see</h2>
 * Linux publishes this JVM's descriptors as symlinks under {@code /proc/self/fd}, so an open file is a link whose
 * target is its path. Reading them costs microseconds and needs no agent, no instrumentation and no cooperation
 * from the code under test — which is the property that matters, since the leaks worth catching are the ones
 * nobody thought about.
 *
 * <p>Where {@code /proc} is absent (Windows, macOS) this reports nothing rather than guessing. That is not a gap:
 * on Windows the leak is not something to detect, it is something that already threw. This is the detector for the
 * platform where the same mistake is free.
 */
final class OpenHandles {

    private OpenHandles() {
    }

    /** Whether this platform can answer the question at all; false on Windows and macOS, where /proc is absent. */
    static boolean detectable() {
        return Files.isDirectory(Path.of("/proc/self/fd"));
    }

    /**
     * Every regular file under {@code dir} this JVM still has open, as absolute paths, sorted and deduplicated.
     *
     * <p>Descriptors come and go while this walks — a GC-closed stream, a background thread — so a link that
     * vanishes mid-read is skipped rather than raised: it is by definition not a handle still being held.
     */
    static List<String> under(Path dir) {
        if (!detectable()) {
            return List.of();
        }
        Path root = dir.toAbsolutePath().normalize();
        List<String> held = new ArrayList<>();
        try (Stream<Path> fds = Files.list(Path.of("/proc/self/fd"))) {
            for (Path fd : (Iterable<Path>) fds::iterator) {
                Path target;
                try {
                    target = Files.readSymbolicLink(fd);
                } catch (IOException closedWhileWalking) {
                    continue;
                }
                if (target.isAbsolute() && target.normalize().startsWith(root)) {
                    held.add(target.toString());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read /proc/self/fd", e);
        }
        return held.stream().distinct().sorted().toList();
    }

    /**
     * Fails when any handle is still held under {@code dir}, with a message that explains the Windows consequence.
     *
     * <p>The message is the whole value of this check. A leaked descriptor is not self-evidently a defect — it
     * costs nothing on the platform reading the message — so the assertion has to carry the reason it matters, or
     * the next person deletes it as pedantry.
     */
    static void assertNoneUnder(Path dir, String what) {
        List<String> held = under(dir);
        if (held.isEmpty()) {
            return;
        }
        throw new AssertionError(what + " left " + held.size() + " file handle(s) open under " + dir + ": " + held
                + ". This passes on Linux, where a rename or delete over an open file succeeds, and fails on "
                + "Windows with AccessDeniedException — including JUnit's own @TempDir cleanup, and any later "
                + "rewrite of the pending log, which renames a replacement over the file this handle is on. "
                + "Close what the test opens: ProjectSpace.close() releases the log handle.");
    }
}
