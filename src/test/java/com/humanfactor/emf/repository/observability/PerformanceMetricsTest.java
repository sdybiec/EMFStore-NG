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
    }

    @Test void exportsPrometheusFamilies() {
        PerformanceMetrics m = new PerformanceMetrics();
        m.recordResolveReplayDepth(2);
        m.recordCommit();
        m.recordStaleBaseRejection();
        PrometheusExporter exporter = new PrometheusExporter();
        m.export(exporter);
        String text = exporter.expose();

        assertTrue(text.contains("# TYPE vellum_resolve_replay_depth histogram"), text);
        assertTrue(text.contains("vellum_resolve_replay_depth_bucket"), text);
        assertTrue(text.contains("vellum_resolve_replay_depth_peak 2"), text);
        assertTrue(text.contains("vellum_commits_total 1"), text);
        assertTrue(text.contains("vellum_commit_stale_base_rejections_total 1"), text);
    }
}
