package com.vellum.workbench.app;

import com.vellum.workbench.ui.PlatformLocations;
import com.vellum.workbench.ui.logging.PlatformLog;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;

/**
 * Captures a diagnosis when the SWT UI thread stops responding — the "froze with no trace, but the process is still
 * running" failure that {@code installUncaughtExceptionLogger} cannot catch (a hang throws no exception). It posts a
 * lightweight ping to the display on a schedule; when a ping is not serviced within {@link #STALL_MS}, the UI thread
 * is stuck, so the watchdog dumps <em>every</em> thread's full stack — with held locks and any detected deadlock — to
 * stderr, the platform {@code .log}, and a dedicated {@code vellum-ui-freeze-*.txt} file. That dump names exactly what
 * the UI thread is blocked on (a synchronous network call, a lock held by a background thread, a {@code syncExec}
 * cycle), which is what a static read of the code cannot pin down.
 *
 * <p>Purely diagnostic: it runs on its own daemon thread, touches SWT only through {@link Display#asyncExec} (legal
 * off the UI thread) and never changes behavior. It tolerates a genuinely slow operation by only reporting after a
 * multi-second stall and re-dumping on an interval, so a permanent freeze is distinguishable from a long one.
 */
final class UiFreezeWatchdog {

    private static final PlatformLog LOG = PlatformLog.forClass(UiFreezeWatchdog.class); // ADR 0010: OSGi Log Service
    private static final long POLL_MS = 1_000;      // how often a ping is posted / the stall is re-measured
    private static final long STALL_MS = 8_000;     // a UI thread unresponsive this long is treated as frozen
    private static final long REDUMP_MS = 20_000;   // while still frozen, dump again this often (proves it is stuck)
    private static final int MAX_DUMPS = 6;         // cap the dumps for one freeze episode so a wedge does not spam

    private final Display display;
    private final Thread thread;
    private volatile boolean running = true;
    private volatile boolean acked = true; // the last ping was serviced by the UI thread
    private volatile long probeAtNanos;

    private UiFreezeWatchdog(Display display) {
        this.display = display;
        this.thread = new Thread(this::watch, "vellum-ui-freeze-watchdog");
        this.thread.setDaemon(true);
    }

    /** Start watching {@code display}'s UI thread. Returns a handle whose {@link #stop()} ends the watchdog. */
    static UiFreezeWatchdog start(Display display) {
        UiFreezeWatchdog watchdog = new UiFreezeWatchdog(display);
        watchdog.thread.start();
        return watchdog;
    }

    void stop() {
        running = false;
        thread.interrupt();
    }

    private void watch() {
        long nextDumpAtMs = STALL_MS;
        int dumps = 0;
        while (running && !display.isDisposed()) {
            if (acked) {
                acked = false;
                probeAtNanos = System.nanoTime();
                try {
                    display.asyncExec(() -> acked = true); // serviced only when the UI thread pumps events again
                } catch (SWTException disposed) {
                    return; // display went away — nothing left to watch
                }
            }
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException stopped) {
                return;
            }
            long stallMs = acked ? 0 : (System.nanoTime() - probeAtNanos) / 1_000_000;
            if (stallMs >= nextDumpAtMs && dumps < MAX_DUMPS) {
                dumpThreads(stallMs, ++dumps);
                nextDumpAtMs = stallMs + REDUMP_MS;
            } else if (stallMs == 0) {
                nextDumpAtMs = STALL_MS; // recovered — re-arm for the next episode
                dumps = 0;
            }
        }
    }

    private static void dumpThreads(long stallMs, int dumpNumber) {
        String report = buildReport(stallMs, dumpNumber);
        // stderr first and unconditionally — it survives even when the platform log or the disk cannot be written.
        System.err.println(report);
        try {
            LOG.error(() -> report);
        } catch (RuntimeException loggingFailed) {
            // never let logging the freeze throw
        }
        writeDumpFile(report);
    }

    private static String buildReport(long stallMs, int dumpNumber) {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        StringBuilder out = new StringBuilder(8_192);
        out.append("[vellum] UI THREAD FROZEN — unresponsive for ~").append(stallMs).append(" ms")
                .append(" (dump ").append(dumpNumber).append('/').append(MAX_DUMPS).append(") at ")
                .append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append('\n')
                .append("The SWT UI thread is not dispatching events; the workbench appears hung though the process ")
                .append("is alive. Full thread dump follows — look at the display/main thread's stack for the ")
                .append("blocking call, and at any DEADLOCK section below.\n");

        long[] deadlocked = safeFindDeadlocks(mx);
        if (deadlocked != null && deadlocked.length > 0) {
            out.append("\n*** DEADLOCK DETECTED involving thread ids ");
            for (int i = 0; i < deadlocked.length; i++) {
                out.append(i == 0 ? "" : ", ").append(deadlocked[i]);
            }
            out.append(" ***\n");
        }

        ThreadInfo[] infos;
        try {
            infos = mx.dumpAllThreads(true, true); // include locked monitors + ownable synchronizers
        } catch (RuntimeException unavailable) {
            infos = mx.getThreadInfo(mx.getAllThreadIds(), Integer.MAX_VALUE); // fallback: stacks without lock detail
        }
        for (ThreadInfo info : infos) {
            if (info != null) {
                appendThread(out, info);
            }
        }
        return out.toString();
    }

    private static long[] safeFindDeadlocks(ThreadMXBean mx) {
        try {
            long[] sync = mx.findDeadlockedThreads(); // monitors + ownable synchronizers
            return sync != null ? sync : mx.findMonitorDeadlockedThreads();
        } catch (RuntimeException unsupported) {
            return null;
        }
    }

    private static void appendThread(StringBuilder out, ThreadInfo info) {
        out.append("\n\"").append(info.getThreadName()).append("\" id=").append(info.getThreadId())
                .append(' ').append(info.getThreadState());
        if (info.getLockName() != null) {
            out.append(" on ").append(info.getLockName());
        }
        if (info.getLockOwnerName() != null) {
            out.append(" owned by \"").append(info.getLockOwnerName())
                    .append("\" id=").append(info.getLockOwnerId());
        }
        out.append('\n');
        StackTraceElement[] stack = info.getStackTrace();
        MonitorInfo[] monitors = info.getLockedMonitors();
        for (int i = 0; i < stack.length; i++) {
            out.append("\tat ").append(stack[i]).append('\n');
            for (MonitorInfo monitor : monitors) {
                if (monitor.getLockedStackDepth() == i) {
                    out.append("\t- locked ").append(monitor).append('\n');
                }
            }
        }
        LockInfo[] synchronizers = info.getLockedSynchronizers();
        if (synchronizers.length > 0) {
            out.append("\tLocked ownable synchronizers:\n");
            for (LockInfo synchronizer : synchronizers) {
                out.append("\t- ").append(synchronizer).append('\n');
            }
        }
    }

    /** Best-effort: also drop the dump next to where a user would look for a crash log, named like an hs_err file. */
    private static void writeDumpFile(String report) {
        try {
            Path dir = dumpDir();
            Files.createDirectories(dir);
            Path file = dir.resolve("vellum-ui-freeze-" + System.currentTimeMillis() + ".txt");
            try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8))) {
                writer.print(report);
            }
            System.err.println("[vellum] UI-freeze thread dump written to " + file);
        } catch (IOException | RuntimeException cannotWrite) {
            // the stderr + platform-log copies already carry the report; a missing file is not worth failing over
        }
    }

    /**
     * The Eclipse instance area (the workspace) when resolvable from {@code osgi.instance.area}, else the temp dir.
     *
     * <p>The parse is {@link PlatformLocations}'s, not a third hand-rolled one. This method used to do
     * {@code new URI(area).getPath()}, which throws on the unencoded {@code file:} spec Equinox actually emits —
     * so for any workspace with a space in its path the dump quietly went to the temp directory instead of
     * "next to where a user would look for a crash log", which is this file's own stated reason for writing it.
     */
    private static Path dumpDir() {
        String area = System.getProperty("osgi.instance.area");
        if (area == null) {
            area = System.getProperty("osgi.instance.area.default");
        }
        Path resolved = PlatformLocations.toPath(area);
        return resolved != null ? resolved : Path.of(System.getProperty("java.io.tmpdir"));
    }
}
