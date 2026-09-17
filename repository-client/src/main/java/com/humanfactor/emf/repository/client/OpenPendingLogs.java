package com.humanfactor.emf.repository.client;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Every durable pending log this process currently has open, by path — so that a rename can refuse to replace a
 * file somebody else is still holding.
 *
 * <h2>The gap this fills</h2>
 * {@code NoLeakedPendingLogHandles} enforces that a test does not <b>finish</b> holding a log it opened. That rule
 * cannot see a <em>mid-test</em> overlap: two spaces open across one rename, neither open when the test ends — the
 * shape that actually failed on Windows in {@code PendingDeleteCommitRegressionTest}. Seeing that needs the check
 * at the rename itself, which is here, in production code, where it holds on every platform and in the field and
 * not only under JUnit.
 *
 * <h2>Why a registry rather than reading the OS</h2>
 * The end-of-test rule reads {@code /proc/self/fd}, which is Linux-only and therefore inert on the one platform
 * where the defect is real. A registry maintained by the code that opens and closes the descriptors needs no
 * {@code procfs}, costs one map operation per open and per close — never per append — and, unlike the OS view, can
 * carry <b>where</b> each handle was opened. That stack is the expensive half of the diagnosis: a failure at the
 * rename says where the rename is, which was never the thing anyone needed to find.
 *
 * <h2>Deliberately stricter than the platform, and deterministic because of it</h2>
 * The invariant asserted is "every log opened has been explicitly closed", not "the OS would refuse this rename".
 * Those differ for a handle that was dropped without being closed: the JDK's channel cleaner eventually closes such
 * a descriptor, so Windows would refuse the rename before the cleaner runs and allow it afterwards. Mirroring that
 * would make this guard depend on GC timing, and a guard that fires or not according to when a collection happened
 * is one nobody can act on. An unclosed log is a defect under either reading, so the deterministic reading is the
 * one worth having.
 *
 * <h2>What it cannot see</h2>
 * Another <b>process</b>. This registry is per JVM, so two clients on one workspace directory are outside it; that
 * is a lock file's job, not a handle registry's. Every instance of the class found so far has been in-process —
 * one test, two spaces, one directory.
 */
@com.humanfactor.emf.repository.GwtIncompatible // filesystem impl — stripped from the browser transpile
final class OpenPendingLogs {

    private static final Map<Path, List<Holder>> OPEN = new HashMap<>();

    private OpenPendingLogs() {
    }

    /** One open descriptor, carrying the stack that opened it. */
    static final class Holder {

        private final Path key;
        private final Throwable openedAt;

        private Holder(Path key) {
            this.key = key;
            this.openedAt = new Throwable("the pending log below was opened here and not closed");
        }
    }

    /** Registers a newly opened log. Called after the channel is open, so the file exists and resolves. */
    static Holder opened(Path file) {
        Holder holder = new Holder(key(file));
        synchronized (OPEN) {
            OPEN.computeIfAbsent(holder.key, k -> new ArrayList<>()).add(holder);
        }
        return holder;
    }

    /** Deregisters a closed log; idempotent, and a no-op for a holder that was never registered. */
    static void closed(Holder holder) {
        if (holder == null) {
            return;
        }
        synchronized (OPEN) {
            List<Holder> holders = OPEN.get(holder.key);
            if (holders == null) {
                return;
            }
            holders.remove(holder);
            if (holders.isEmpty()) {
                OPEN.remove(holder.key);
            }
        }
    }

    /**
     * Fails when anything still holds {@code file}.
     *
     * <p>Call it <b>after</b> releasing this component's own handle: what remains at that point belongs to somebody
     * else by construction, which is what makes the check need no notion of ownership.
     */
    static void assertNotHeldElsewhere(Path file, String operation) {
        Path key = key(file);
        int holders;
        Throwable openedAt;
        synchronized (OPEN) {
            List<Holder> live = OPEN.get(key);
            if (live == null || live.isEmpty()) {
                return;
            }
            holders = live.size();
            openedAt = live.get(0).openedAt;
        }
        throw new PendingLogHeldElsewhereException(key, operation, holders, openedAt);
    }

    /** Open handles on {@code file}, for a test that needs to assert on the registry rather than on a rename. */
    static int heldCount(Path file) {
        synchronized (OPEN) {
            List<Holder> live = OPEN.get(key(file));
            return live == null ? 0 : live.size();
        }
    }

    /**
     * The identity two holders of one file must agree on.
     *
     * <p>{@code toRealPath} because the two holders reach the same file by different routes — one from a checkout,
     * one rebuilt from persisted workspace state — and a registry keyed on the spelling would file them separately
     * and report nothing. The fallback covers only a file that is not there, where no handle can block a rename
     * anyway.
     */
    private static Path key(Path file) {
        try {
            return file.toRealPath();
        } catch (IOException notThere) {
            return file.toAbsolutePath().normalize();
        }
    }
}
