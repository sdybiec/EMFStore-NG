package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.TimingStats;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * Opt-in timing instrumentation for the reflective editor's tree hot path — the callbacks the virtualized tree makes
 * for every row it materializes ({@code updateElement}, {@code getText}, …). It exists to answer "where do the
 * seconds go when paging a large branch?" with measurements instead of guesses.
 *
 * <p>Off by default. Enable by adding {@code -Dvellum.tree.profile=true} to the launch VM arguments (e.g. in
 * {@code eclipse.ini}, on its own line after {@code -vmargs}). When off, {@link #enabled()} is a constant-folded
 * {@code false} so the timing calls compile away to nothing. When on, each measured operation's samples accumulate
 * and a one-line summary — count, average, max, total — is written to the Error Log every {@value #FLUSH_EVERY}
 * samples. Watch it in <em>Window &gt; Show View &gt; Error Log</em> while you page down; the op with the large
 * average (or an unexpectedly high count) is the hot spot.
 */
final class TreeProfiler {

    private static final boolean ENABLED = Boolean.getBoolean("vellum.tree.profile");
    private static final int FLUSH_EVERY = 100;
    private static final Map<String, TimingStats> STATS = new ConcurrentHashMap<>();

    private TreeProfiler() {
    }

    /** Constant-folded to {@code false} in production, so the guarded timing calls are eliminated by the JIT. */
    static boolean enabled() {
        return ENABLED;
    }

    /** Record an elapsed sample (nanoseconds) for {@code op}; flush a summary to the log every FLUSH_EVERY samples. */
    static void record(String op, long elapsedNanos) {
        TimingStats stats = STATS.computeIfAbsent(op, key -> new TimingStats());
        stats.record(elapsedNanos);
        if (stats.count() >= FLUSH_EVERY) {
            log(stats.summary(op));
            stats.reset();
        }
    }

    private static void log(String message) {
        Bundle bundle = FrameworkUtil.getBundle(TreeProfiler.class);
        if (bundle != null) {
            Platform.getLog(bundle).log(new Status(IStatus.INFO, bundle.getSymbolicName(), message));
        }
    }
}
