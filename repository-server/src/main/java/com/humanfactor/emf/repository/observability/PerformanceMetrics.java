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
    private final LongAdder metamodelSkewRejections = new LongAdder();
    private final LongAdder conformanceFindings = new LongAdder();
    private final LongAdder conformanceValidatorFailures = new LongAdder();

    private final Histogram lockHoldSeconds = new Histogram(); // default Prometheus seconds buckets
    private final LongAdder lockAcquiresGranted = new LongAdder();
    private final LongAdder lockAcquiresRejected = new LongAdder();
    private final LongAdder lockStaleBreaks = new LongAdder();

    private final LongAdder softConflictSweeps = new LongAdder();
    private final LongAdder softConflictSweepFailures = new LongAdder();
    private final LongAccumulator softConflictViolations = new LongAccumulator((prev, next) -> next, -1);

    private volatile Supplier<ConformanceAuditSource> conformanceAudit; // optional (§14.1, ADR 0019 slice 5)
    private volatile Supplier<? extends java.util.Map<String, ? extends Number>> blobFallbacks;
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

    /**
     * A commit was refused because the client declared a metamodel the project is not under.
     *
     * <p>Worth a counter of its own rather than folding into the other refusals, because it means
     * something an operator can act on: a build of the wrong vintage is writing, or trying to. One such
     * rejection is a misconfigured client; a rising rate during a rollout is the rollout.
     */
    public void recordMetamodelSkewRejection() { metamodelSkewRejections.increment(); }

    /** A commit accepted while violating its project's metamodel, under {@code ConformancePosture.FLAG}. */
    public void recordConformanceFinding() { conformanceFindings.increment(); }

    /**
     * A conformance validator that <b>threw</b> rather than answering, under {@code FLAG}.
     *
     * <p>Counted separately and deliberately: a flagging server whose validator always throws reports
     * zero violations and looks exactly like a conformant project. Without this counter the feature's
     * own failure mode is indistinguishable from its success.
     */
    public void recordConformanceValidatorFailure() { conformanceValidatorFailures.increment(); }

    /** A {@code sync} lock was released after being held for {@code millis} — the hold-time signal. */
    public void recordLockHoldMillis(long millis) { lockHoldSeconds.observe(millis / 1000.0); }

    public void recordLockGranted() { lockAcquiresGranted.increment(); }

    public void recordLockRejected() { lockAcquiresRejected.increment(); }

    public void recordLockStaleBreak() { lockStaleBreaks.increment(); }

    /**
     * A soft-conflict sweep finished, having found {@code violations} model-integrity violations across the
     * projects it reached (spec §8.5).
     *
     * <h2>Why the violation count is a gauge and the sweeps are a counter</h2>
     * A violation is <b>standing state</b>, not an event: a containment cycle at a branch head is found again by
     * every later sweep until someone fixes it. Summing those finds would make one un-repaired cycle read as an
     * escalating incident — the rate would rise with the sweep interval and with nothing else. So the count is
     * the <em>last sweep's</em> figure, replaced each pass, and the passes themselves are what accumulates.
     *
     * <p>Read the three together. Sweeps rising with violations at zero is the healthy shape. Violations above
     * zero says the fleet is carrying a model the invariants reject. Sweeps flat says nothing is running at all,
     * which is the state this node was in before the service was wired to anything — and the distinction the
     * gauge alone cannot make, because "no violations found" and "nobody looked" are both a quiet number.
     */
    public void recordSoftConflictSweep(long violations) {
        softConflictSweeps.increment();
        softConflictViolations.accumulate(violations);
    }

    /**
     * One project's soft-conflict check threw and the sweep moved on to the next.
     *
     * <p>Separate from the violation gauge on purpose: a project that could not be checked has an
     * <em>unknown</em> integrity status, which is not the same as a clean one, and a sweep that silently skipped
     * half the store would otherwise export the same zero as a sweep that cleared it.
     */
    public void recordSoftConflictSweepFailure() { softConflictSweepFailures.increment(); }

    /**
     * Attaches a snapshot cache (spec §12) so its hit ratio and residency are exported on scrape. The source
     * is pulled fresh at each {@link #export}, so pass a supplier over the live cache, e.g.
     * {@code metrics.trackSnapshotCache(() -> cachingProvider.cache().stats())}.
     */
    public void trackSnapshotCache(Supplier<CacheStatsSource> source) { this.snapshotCache = source; }

    /** Attaches a snapshot-cache reuse-distance profiler (spec §13.3.1); its distribution exports on scrape. */
    public void trackReuseDistance(ReuseDistanceProfiler profiler) { this.reuseProfiler = profiler; }

    /**
     * Attaches an off-thread conformance audit (§14.1, ADR 0019 slice 5) so its backlog, throughput and
     * back-pressure export on scrape. Pulled fresh at each {@link #export}, so pass a supplier over the live
     * audit: {@code metrics.trackConformanceAudit(() -> service.conformanceAudit().orElse(null))}.
     *
     * <p>Unattached, the backlog exports as {@code -1}. That is the reading for a node whose flagging runs on the
     * committing thread, and it is deliberately not {@code 0}: a zero backlog is the claim that an audit is
     * running and has caught up, and a node with no audit at all must not make it.
     */
    public void trackConformanceAudit(Supplier<ConformanceAuditSource> source) { this.conformanceAudit = source; }

    /**
     * Attaches the store's count of one-field questions that fell back to the blob, by question (Sonoteca D-1034):
     * {@code metrics.trackBlobFallbacks(jdbcProvider::blobFallbacks)}. Not attached, the family is not exported,
     * because an in-memory store has no columns to fall back from and a zero would claim it had been measured.
     */
    public void trackBlobFallbacks(Supplier<? extends java.util.Map<String, ? extends Number>> source) {
        this.blobFallbacks = source;
    }

    // ---- reads ----

    public Histogram resolveReplayDepth() { return resolveReplayDepth; }

    public long peakReplayDepth() { return peakReplayDepth.get(); }

    public long commits() { return commits.sum(); }

    public long staleBaseRejections() { return staleBaseRejections.sum(); }

    /** Commits refused because another client held the sync lock — see {@link #recordLockedCommitRejection}. */
    public long lockedCommitRejections() { return lockedCommitRejections.sum(); }

    /** Commits refused for a declared metamodel that is not the project's — see {@link #recordMetamodelSkewRejection}. */
    public long metamodelSkewRejections() { return metamodelSkewRejections.sum(); }

    /** Commits accepted while non-conformant — see {@link #recordConformanceFinding}. */
    public long conformanceFindings() { return conformanceFindings.sum(); }

    /** Conformance validations that threw — see {@link #recordConformanceValidatorFailure}. */
    public long conformanceValidatorFailures() { return conformanceValidatorFailures.sum(); }

    /** Fraction of commit attempts rejected for a stale base — the optimistic-contention signal (0 if none). */
    public double staleBaseRejectionRatio() {
        long attempts = commits() + staleBaseRejections();
        return attempts == 0 ? 0.0 : (double) staleBaseRejections() / attempts;
    }

    public Histogram lockHoldSeconds() { return lockHoldSeconds; }

    public long lockAcquiresGranted() { return lockAcquiresGranted.sum(); }

    public long lockAcquiresRejected() { return lockAcquiresRejected.sum(); }

    public long lockStaleBreaks() { return lockStaleBreaks.sum(); }

    /** Soft-conflict sweeps completed since start. Zero means the sweep is off or has not run yet. */
    public long softConflictSweeps() { return softConflictSweeps.sum(); }

    /** Projects whose soft-conflict check threw, leaving their integrity status unknown. */
    public long softConflictSweepFailures() { return softConflictSweepFailures.sum(); }

    /** Violations found by the most recent sweep, or {@code -1} when no sweep has completed. */
    public long softConflictViolations() { return softConflictViolations.get(); }

    /** Fraction of {@code sync}-lock acquire attempts refused — the lock-contention signal (0 if none). */
    public double lockContentionRatio() {
        long attempts = lockAcquiresGranted() + lockAcquiresRejected();
        return attempts == 0 ? 0.0 : (double) lockAcquiresRejected() / attempts;
    }

    // ---- export ----

    /** Renders this slice onto the shared exporter (spec §13.3). */
    public void export(PrometheusExporter exporter) {
        // Questions about one field that a row's columns could not answer, so the blob did (Sonoteca D-1034). A
        // row an older build wrote falls back once and is then filled, so the expected shape after an upgrade is
        // a rise that stops; one that keeps rising is old rows being asked about and never filled.
        Supplier<? extends java.util.Map<String, ? extends Number>> fallbacks = blobFallbacks;
        if (fallbacks != null) {
            exporter.counter("vellum_store_blob_fallbacks_total",
                    "One-field questions (header, state-digest, has-snapshot, branch) a stored row could not answer "
                            + "from its columns, so the version's blob was read -- for all but branch, decoded whole",
                    "question", fallbacks.get());
        }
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
        exporter.counter("vellum_commit_metamodel_skew_rejections_total",
                "Commits refused because the client declared a metamodel the project is not under (§14.1's "
                        + "vintage check) — a build of the wrong version is writing, or trying to",
                metamodelSkewRejections());
        exporter.counter("vellum_commit_conformance_findings_total",
                "Commits accepted while violating the project's metamodel (§14.1 under the FLAG posture) — a "
                        + "rising rate names a writer that is not building conformant state",
                conformanceFindings());
        exporter.counter("vellum_commit_conformance_validator_failures_total",
                "Conformance validations that threw instead of answering — read with conformance_findings, "
                        + "because a validator that always throws reports no violations and looks healthy",
                conformanceValidatorFailures());
        // The backlog is the metric that makes an asynchronous audit honest: once the examination trails the
        // commit, "no findings" means "nothing found YET", and nothing else on this scrape can tell an operator
        // which. Exported unconditionally, -1 when no audit is attached, so "flagging runs inline" and "the
        // audit has caught up" are different readings rather than the same quiet zero.
        Supplier<ConformanceAuditSource> auditSource = conformanceAudit;
        ConformanceAuditSource audit = auditSource == null ? null : auditSource.get();
        exporter.gauge("vellum_commit_conformance_audit_backlog",
                "Committed versions awaiting off-thread conformance validation (§14.1) — a backlog above zero "
                        + "means a clean conformance report is a lower bound; -1 when the validation runs on the "
                        + "committing thread instead",
                audit == null ? -1 : audit.backlog());
        if (audit != null) {
            exporter.counter("vellum_commit_conformance_audits_total",
                    "Conformance examinations completed off the committing thread — flat with a non-zero backlog "
                            + "means the audit has stopped running, which reads exactly like a conformant fleet",
                    audit.audits());
            exporter.counter("vellum_commit_conformance_audit_backpressure_total",
                    "Conformance examinations that had to run on the committing thread because the queue was "
                            + "full or the executor refused — a slower commit, never a lost finding; a rising "
                            + "rate sizes the executor",
                    audit.backPressure());
        }

        exporter.counter("vellum_lock_stale_breaks_total",
                "Expired leases reclaimed from a dead holder (spec §14.8 stale-lock break)", lockStaleBreaks());

        exporter.counter("vellum_soft_conflict_sweeps_total",
                "Soft-conflict sweeps completed (spec §8.5) — flat means nothing is checking model integrity",
                softConflictSweeps());
        exporter.counter("vellum_soft_conflict_sweep_failures_total",
                "Projects whose soft-conflict check threw, leaving their integrity status unknown rather than "
                        + "clean", softConflictSweepFailures());
        // -1 until a sweep completes, so "no sweep has run" and "a sweep found nothing" are different readings.
        // Exported unconditionally: a gauge that appears only once it is non-zero cannot be alerted on.
        exporter.gauge("vellum_soft_conflict_violations",
                "Model-integrity violations found by the most recent sweep — standing state, replaced each pass, "
                        + "-1 before the first sweep completes", softConflictViolations());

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
