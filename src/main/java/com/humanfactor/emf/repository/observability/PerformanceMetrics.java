package com.humanfactor.emf.repository.observability;

import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/**
 * A first slice of server performance-tuning metrics for operations teams (spec §13.3). It
 * instruments the two tunables ops turn most:
 *
 * <ul>
 *   <li><b>Snapshot spacing</b> — {@code resolveReplayDepth}: the number of change packages replayed
 *       to materialize a version. The other half of the tradeoff (snapshot storage) is already
 *       visible on disk, so this is the missing signal: rising replay depth ⇒ shorten the interval.</li>
 *   <li><b>Optimistic-commit contention</b> — {@code commits} vs {@code staleBaseRejections}: a high
 *       rejection ratio means clients keep colliding on the branch head and should move to locked
 *       sync or finer branching.</li>
 * </ul>
 *
 * <p>Thread-safe and cheap ({@link LongAdder}/{@link LongAccumulator}/{@link Histogram}); rendered onto
 * the existing {@link PrometheusExporter} so it reaches the {@code /metrics} scrape with no new plumbing.
 */
public final class PerformanceMetrics {

    /** Buckets for replay depth (counts, not seconds): 0,1,2,4,…,256 versions replayed. */
    private static final double[] REPLAY_DEPTH_BUCKETS = {0, 1, 2, 4, 8, 16, 32, 64, 128, 256};

    private final Histogram resolveReplayDepth = new Histogram(REPLAY_DEPTH_BUCKETS);
    private final LongAccumulator peakReplayDepth = new LongAccumulator(Math::max, 0);
    private final LongAdder commits = new LongAdder();
    private final LongAdder staleBaseRejections = new LongAdder();

    // ---- recording (called from the instrumented engine/service) ----

    public void recordResolveReplayDepth(int depth) {
        resolveReplayDepth.observe(depth);
        peakReplayDepth.accumulate(depth);
    }

    public void recordCommit() { commits.increment(); }

    public void recordStaleBaseRejection() { staleBaseRejections.increment(); }

    // ---- reads ----

    public Histogram resolveReplayDepth() { return resolveReplayDepth; }

    public long peakReplayDepth() { return peakReplayDepth.get(); }

    public long commits() { return commits.sum(); }

    public long staleBaseRejections() { return staleBaseRejections.sum(); }

    /** Fraction of commit attempts rejected for a stale base — the optimistic-contention signal (0 if none). */
    public double staleBaseRejectionRatio() {
        long attempts = commits() + staleBaseRejections();
        return attempts == 0 ? 0.0 : (double) staleBaseRejections() / attempts;
    }

    // ---- export ----

    /** Renders this slice onto the shared exporter (spec §13.3). */
    public void export(PrometheusExporter exporter) {
        exporter.histogram("vellum_resolve_replay_depth",
                "Change packages replayed to materialize a version (snapshot-interval tuning)", resolveReplayDepth);
        exporter.gauge("vellum_resolve_replay_depth_peak",
                "Highest replay depth observed since start", peakReplayDepth.get());
        exporter.counter("vellum_commits_total", "Successful optimistic commits", commits());
        exporter.counter("vellum_commit_stale_base_rejections_total",
                "Commits rejected because the base was stale (optimistic contention)", staleBaseRejections());
    }
}
