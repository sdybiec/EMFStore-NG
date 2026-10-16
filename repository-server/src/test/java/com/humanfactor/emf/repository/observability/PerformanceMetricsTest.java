package com.humanfactor.emf.repository.observability;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** First metrics slice (spec §13.3): the collector and its Prometheus export. */
class PerformanceMetricsTest {

    @Test void replayDepthRecordsHistogramSumAndPeak() {
        PerformanceMetrics m = new PerformanceMetrics();
        m.recordResolveReplayDepth(0);
        m.recordResolveReplayDepth(3);
        m.recordResolveReplayDepth(3);
        assertEquals(3, m.resolveReplayDepth().count());
        assertEquals(6.0, m.resolveReplayDepth().sum());
        assertEquals(3, m.peakReplayDepth());
    }

    @Test void commitContentionRatioIsRejectionsOverAttempts() {
        PerformanceMetrics m = new PerformanceMetrics();
        m.recordCommit();
        m.recordCommit();
        m.recordCommit();
        m.recordStaleBaseRejection();
        assertEquals(3, m.commits());
        assertEquals(1, m.staleBaseRejections());
        assertEquals(0.25, m.staleBaseRejectionRatio()); // 1 of 4 attempts
    }

    @Test void ratioIsZeroWithNoActivity() {
        assertEquals(0.0, new PerformanceMetrics().staleBaseRejectionRatio());
        assertEquals(0.0, new PerformanceMetrics().lockContentionRatio());
    }

    @Test void lockContentionRatioIsRejectionsOverAcquireAttempts() {
        PerformanceMetrics m = new PerformanceMetrics();
        m.recordLockGranted();
        m.recordLockGranted();
        m.recordLockGranted();
        m.recordLockRejected();
        m.recordLockStaleBreak();
        m.recordLockHoldMillis(2000);
        assertEquals(3, m.lockAcquiresGranted());
        assertEquals(1, m.lockAcquiresRejected());
        assertEquals(1, m.lockStaleBreaks());
        assertEquals(0.25, m.lockContentionRatio()); // 1 of 4 attempts
        assertEquals(2.0, m.lockHoldSeconds().sum());
    }

    @Test void exportsPrometheusFamilies() {
        PerformanceMetrics m = new PerformanceMetrics();
        m.recordResolveReplayDepth(2);
        m.recordCommit();
        m.recordStaleBaseRejection();
        m.recordLockGranted();
        m.recordLockRejected();
        m.recordLockStaleBreak();
        m.recordMetamodelSkewRejection();
        m.recordConformanceFinding();
        m.recordConformanceValidatorFailure();
        m.recordLockHoldMillis(1500);
        PrometheusExporter exporter = new PrometheusExporter();
        m.export(exporter);
        String text = exporter.expose();

        assertTrue(text.contains("# TYPE vellum_resolve_replay_depth histogram"), text);
        assertTrue(text.contains("vellum_resolve_replay_depth_bucket"), text);
        assertTrue(text.contains("vellum_resolve_replay_depth_peak 2"), text);
        assertTrue(text.contains("vellum_commits_total 1"), text);
        assertTrue(text.contains("vellum_commit_stale_base_rejections_total 1"), text);
        assertTrue(text.contains("# TYPE vellum_lock_hold_seconds histogram"), text);
        assertTrue(text.contains("vellum_lock_hold_seconds_bucket"), text);
        assertTrue(text.contains("vellum_lock_acquires_granted_total 1"), text);
        assertTrue(text.contains("vellum_lock_acquires_rejected_total 1"), text);
        assertTrue(text.contains("vellum_lock_stale_breaks_total 1"), text);
        // Exported, not merely counted: the skew rejection is the one refusal an operator can act on by
        // stopping a rollout, and a counter no scrape can see is not an operator signal.
        assertTrue(text.contains("vellum_commit_metamodel_skew_rejections_total 1"), text);
        // Under FLAG the commit is kept, so the counter is the only trace a non-conformant write leaves in
        // the scrape; and a validator that threw is counted apart from one that found violations, because
        // the first means nobody knows and the second means somebody should look.
        assertTrue(text.contains("vellum_commit_conformance_findings_total 1"), text);
        assertTrue(text.contains("vellum_commit_conformance_validator_failures_total 1"), text);
        // -1 and not absent, because an alert cannot be written against a series that only appears once it is
        // interesting. This is the reading for a node whose flagging runs on the committing thread, where a
        // report needs no qualification (ADR 0019 slice 5).
        assertTrue(text.contains("vellum_commit_conformance_audit_backlog -1"), text);
        assertTrue(!text.contains("vellum_commit_conformance_audits_total"), text);
    }

    /**
     * The off-thread audit's three families (§14.1, ADR 0019 slice 5).
     *
     * <p>The backlog is the one that has to be exported: once the examination trails the commit, "no findings"
     * means "nothing found <em>yet</em>", and the conformance counters alone read identically either way. The
     * throughput counter is here for the same reason the soft-conflict sweep counter is — a backlog above zero
     * with a flat audit count is an audit that has stopped, which otherwise looks exactly like a conformant
     * fleet.
     */
    @Test void exportsConformanceAuditFamiliesWhenOneIsTracked() {
        PerformanceMetrics m = new PerformanceMetrics();
        m.trackConformanceAudit(() -> new ConformanceAuditSource() {
            @Override public long backlog() { return 7; }
            @Override public long audits() { return 42; }
            @Override public long backPressure() { return 3; }
        });
        PrometheusExporter exporter = new PrometheusExporter();
        m.export(exporter);
        String text = exporter.expose();

        assertTrue(text.contains("vellum_commit_conformance_audit_backlog 7"), text);
        assertTrue(text.contains("vellum_commit_conformance_audits_total 42"), text);
        assertTrue(text.contains("vellum_commit_conformance_audit_backpressure_total 3"), text);
    }

    @Test void exportsSnapshotCacheFamiliesOnlyWhenTracked() {
        PerformanceMetrics untracked = new PerformanceMetrics();
        PrometheusExporter e0 = new PrometheusExporter();
        untracked.export(e0);
        assertTrue(!e0.expose().contains("vellum_snapshot_cache"), "no cache families until one is tracked");

        PerformanceMetrics m = new PerformanceMetrics();
        m.trackSnapshotCache(() -> new CacheStatsSource() {
            @Override public long hits() { return 3; }
            @Override public long misses() { return 1; }
            @Override public long evictions() { return 2; }
            @Override public long residentBytes() { return 4096; }
            @Override public int entries() { return 5; }
        });
        PrometheusExporter exporter = new PrometheusExporter();
        m.export(exporter);
        String text = exporter.expose();

        assertTrue(text.contains("# TYPE vellum_snapshot_cache_hit_ratio gauge"), text);
        assertTrue(text.contains("vellum_snapshot_cache_hits_total 3"), text);
        assertTrue(text.contains("vellum_snapshot_cache_misses_total 1"), text);
        assertTrue(text.contains("vellum_snapshot_cache_evictions_total 2"), text);
        assertTrue(text.contains("vellum_snapshot_cache_entries 5"), text);
        assertTrue(text.contains("vellum_snapshot_cache_hit_ratio 0.75"), text); // 3 / (3 + 1)
    }

    @Test void exportsReuseDistanceWhenTracked() {
        PerformanceMetrics m = new PerformanceMetrics();
        ReuseDistanceProfiler profiler = new ReuseDistanceProfiler(1_000, 8_000, 1);
        profiler.access("a", 100);
        profiler.access("a", 100);
        m.trackReuseDistance(profiler);
        PrometheusExporter exporter = new PrometheusExporter();
        m.export(exporter);
        String text = exporter.expose();

        assertTrue(text.contains("vellum_snapshot_cache_reuse_distance_bytes_bucket"), text);
        assertTrue(text.contains("vellum_snapshot_cache_cold_accesses_total 1"), text);
    }
}
