package com.humanfactor.emf.repository.observability;

import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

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
 *   <li><b>Sync-lock behavior</b> (spec §7.3, §14.8) — {@code lockHoldSeconds} plus the granted /
 *       rejected / stale-break counters: how long {@code sync} locks are held, how often an acquire is
 *       refused (the contention signal — in this non-blocking lease model a refused client backs off
 *       and retries, so rejections are the "wait" driver), and how often a dead holder's stale lease had
 *       to be broken. Long holds or many stale breaks point at clients that lock too coarsely or crash
 *       mid-sync; a high reject ratio says the lease is a bottleneck.</li>
 *   <li><b>Snapshot cache</b> (spec §12) — an optional, attached {@link CacheStatsSource}: hit ratio,
 *       residency, and eviction rate. A hit ratio that stays low while residency pins at the budget means the
 *       working set outgrew the cache — grow the budget or expect the store-read cost.</li>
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
    private final LongAdder lockedCommitRejections = new LongAdder();

    private final Histogram lockHoldSeconds = new Histogram(); // default Prometheus seconds buckets
    private final LongAdder lockAcquiresGranted = new LongAdder();
    private final LongAdder lockAcquiresRejected = new LongAdder();
    private final LongAdder lockStaleBreaks = new LongAdder();

    private volatile Supplier<CacheStatsSource> snapshotCache; // optional (spec §12, §13.3.1)
    private volatile ReuseDistanceProfiler reuseProfiler;      // optional cache diagnostic (spec §13.3.1)

    // ---- recording (called from the instrumented engine/service) ----

    public void recordResolveReplayDepth(int depth) {
        resolveReplayDepth.observe(depth);
        peakReplayDepth.accumulate(depth);
    }

    public void recordCommit() { commits.increment(); }

    public void recordStaleBaseRejection() { staleBaseRejections.increment(); }

    /**
     * A commit was refused because another client held the sync lock (spec §7.3).
     *
     * <h2>Why this counter is not redundant with the acquire-side one</h2>
     * {@link #recordLockRejected()} counts a refused <em>acquisition</em> — a client asked for the lock and was
     * told no, which is ordinary contention and is what a backoff exists for. This counts something else and
     * rarer: a <em>commit</em> that arrived while someone else held the project. There are only two ways to be
     * here, and both are worth a look:
     *
     * <ul>
     *   <li>The committer never took the lock. A lock is not required to commit, only honoured while held, so
     *       this is a client on the optimistic path colliding with one on the locked path.</li>
     *   <li>The committer's own lease expired mid-sync and another client reclaimed the project. The slow client
     *       then finishes its merge and is refused — safely, but having done the work for nothing.</li>
     * </ul>
     *
     * <p>Until this existed the refusal was a WARN line and nothing else, so the one of the three locked-path
     * rejection causes that bites hardest in production was the one an operator could not graph. Read it next to
     * {@link #lockStaleBreaks()}: stale breaks rising alongside it is the second case, and points at a lease
     * shorter than the work rather than at contention.
     */
    public void recordLockedCommitRejection() { lockedCommitRejections.increment(); }

    /** A {@code sync} lock was released after being held for {@code millis} — the hold-time signal. */
    public void recordLockHoldMillis(long millis) { lockHoldSeconds.observe(millis / 1000.0); }

    public void recordLockGranted() { lockAcquiresGranted.increment(); }

    public void recordLockRejected() { lockAcquiresRejected.increment(); }

    public void recordLockStaleBreak() { lockStaleBreaks.increment(); }

    /**
     * Attaches a snapshot cache (spec §12) so its hit ratio and residency are exported on scrape. The source
     * is pulled fresh at each {@link #export}, so pass a supplier over the live cache, e.g.
     * {@code metrics.trackSnapshotCache(() -> cachingProvider.cache().stats())}.
     */
    public void trackSnapshotCache(Supplier<CacheStatsSource> source) { this.snapshotCache = source; }

    /** Attaches a snapshot-cache reuse-distance profiler (spec §13.3.1); its distribution exports on scrape. */
    public void trackReuseDistance(ReuseDistanceProfiler profiler) { this.reuseProfiler = profiler; }

    // ---- reads ----

    public Histogram resolveReplayDepth() { return resolveReplayDepth; }

    public long peakReplayDepth() { return peakReplayDepth.get(); }

    public long commits() { return commits.sum(); }

    public long staleBaseRejections() { return staleBaseRejections.sum(); }

    /** Commits refused because another client held the sync lock — see {@link #recordLockedCommitRejection}. */
    public long lockedCommitRejections() { return lockedCommitRejections.sum(); }

    /** Fraction of commit attempts rejected for a stale base — the optimistic-contention signal (0 if none). */
    public double staleBaseRejectionRatio() {
        long attempts = commits() + staleBaseRejections();
        return attempts == 0 ? 0.0 : (double) staleBaseRejections() / attempts;
    }

    public Histogram lockHoldSeconds() { return lockHoldSeconds; }

    public long lockAcquiresGranted() { return lockAcquiresGranted.sum(); }

    public long lockAcquiresRejected() { return lockAcquiresRejected.sum(); }

    public long lockStaleBreaks() { return lockStaleBreaks.sum(); }

    /** Fraction of {@code sync}-lock acquire attempts refused — the lock-contention signal (0 if none). */
    public double lockContentionRatio() {
        long attempts = lockAcquiresGranted() + lockAcquiresRejected();
        return attempts == 0 ? 0.0 : (double) lockAcquiresRejected() / attempts;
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
        exporter.histogram("vellum_lock_hold_seconds",
                "How long a sync lock was held before release (lock-scope tuning)", lockHoldSeconds);
        exporter.counter("vellum_lock_acquires_granted_total", "Sync-lock acquisitions granted",
                lockAcquiresGranted());
        exporter.counter("vellum_lock_acquires_rejected_total",
                "Sync-lock acquisitions refused because a live lease was held (lock contention)",
                lockAcquiresRejected());
        exporter.counter("vellum_commit_locked_rejections_total",
                "Commits refused because another client held the sync lock — either a committer that never took "
                        + "the lock, or one whose own lease expired mid-sync (read with lock_stale_breaks)",
                lockedCommitRejections());
        exporter.counter("vellum_lock_stale_breaks_total",
                "Expired leases reclaimed from a dead holder (spec §14.8 stale-lock break)", lockStaleBreaks());

        Supplier<CacheStatsSource> cacheSource = snapshotCache;
        CacheStatsSource cache = cacheSource == null ? null : cacheSource.get();
        if (cache != null) {
            exporter.counter("vellum_snapshot_cache_hits_total",
                    "Snapshot-cache hits — a decoded version served from memory (spec §12)", cache.hits());
            exporter.counter("vellum_snapshot_cache_misses_total",
                    "Snapshot-cache misses — a version read and decoded from the store", cache.misses());
            exporter.counter("vellum_snapshot_cache_evictions_total",
                    "Snapshot-cache entries evicted to honor the byte budget", cache.evictions());
            exporter.gauge("vellum_snapshot_cache_hit_ratio",
                    "Snapshot-cache hit ratio — the signal that sizes the byte budget against the working set",
                    cache.hitRatio());
            exporter.gauge("vellum_snapshot_cache_resident_bytes",
                    "Snapshot-cache resident weight", cache.residentBytes());
            exporter.gauge("vellum_snapshot_cache_entries", "Snapshot-cache entry count", cache.entries());
        }

        ReuseDistanceProfiler profiler = reuseProfiler;
        if (profiler != null) {
            profiler.export(exporter);
        }
    }
}
