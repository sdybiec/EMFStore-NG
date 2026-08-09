package com.humanfactor.emf.repository.observability;

import com.humanfactor.emf.repository.tracing.RecordingTracer;
import com.humanfactor.emf.repository.tracing.Span;
import com.humanfactor.emf.repository.tracing.TraceContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for the PROD-08 metrics layer: {@link MetricsTracer} turns span durations into latency
 * histograms and recorded errors into counters, {@link Histogram} buckets correctly, and the
 * {@link PrometheusExporter} renders the histogram family — plus the decorator composes with an underlying
 * tracer so metrics and OpenTelemetry can run off one instrumentation.
 */
class MetricsTracerTest {

    // A fake nanosecond clock advanced by hand, so span durations are deterministic.
    private final AtomicLong now = new AtomicLong();

    @AfterEach
    void clear() {
        TraceContext.set(null);
    }

    private MetricsTracer tracerAdvancingBy(long nanosPerSpan) {
        return new MetricsTracer(com.humanfactor.emf.repository.tracing.Tracer.NOOP, () -> {
            // start reads t, end reads t+delta: advance on every other read.
            long v = now.get();
            now.addAndGet(nanosPerSpan);
            return v;
        });
    }

    @Test
    void recordsSpanDurationIntoaLatencyHistogram() {
        // Each span: start reads t=0, end reads t=50ms → 0.05s observed.
        MetricsTracer tracer = tracerAdvancingBy(50_000_000L);
        try (Span s = tracer.start("commit")) {
            // work
        }
        Histogram h = tracer.durationOf("commit");
        assertEquals(1, h.count());
        assertTrue(h.sum() >= 0.049 && h.sum() <= 0.051, "sum ≈ 0.05s, was " + h.sum());
    }

    @Test
    void recordsErrorsPerOperation() {
        MetricsTracer tracer = new MetricsTracer();
        Span s = tracer.start("commit");
        s.recordError(new IllegalStateException("boom"));
        s.end();
        assertEquals(1, tracer.errorsOf("commit"));
        assertEquals(0, tracer.errorsOf("checkout"));
    }

    @Test
    void exportsHistogramAndErrorFamiliesToPrometheus() {
        MetricsTracer tracer = tracerAdvancingBy(10_000_000L); // 0.01s each
        try (Span s = tracer.start("commit")) {
            s.recordError(new RuntimeException("x"));
        }
        PrometheusExporter ex = new PrometheusExporter();
        tracer.export(ex);
        String text = ex.expose();

        assertTrue(text.contains("# TYPE " + MetricsTracer.DURATION_METRIC + " histogram"), text);
        assertTrue(text.contains(MetricsTracer.DURATION_METRIC + "_bucket{operation=\"commit\",le=\"+Inf\"} 1"), text);
        assertTrue(text.contains(MetricsTracer.DURATION_METRIC + "_count{operation=\"commit\"} 1"), text);
        assertTrue(text.contains(MetricsTracer.ERRORS_METRIC + "{operation=\"commit\"} 1"), text);
    }

    @Test
    void decoratesanUnderlyingTracerSoBothSeeTheSpan() {
        RecordingTracer inner = new RecordingTracer();
        MetricsTracer tracer = new MetricsTracer(inner);
        try (Span s = tracer.start("checkout")) {
            s.attribute("project", "lib");
        }
        // The inner tracer recorded the span (for OTel export)...
        RecordingTracer.Recorded recorded = inner.span("checkout");
        assertTrue(recorded != null && recorded.ended());
        assertEquals("lib", recorded.attributes().get("project"));
        // ...and the metrics tracer recorded a duration.
        assertEquals(1, tracer.durationOf("checkout").count());
    }

    @Test
    void histogramBucketsAreCumulative() {
        Histogram h = new Histogram(new double[] {0.01, 0.1, 1.0});
        h.observe(0.005); // ≤ 0.01
        h.observe(0.05);  // ≤ 0.1
        h.observe(5.0);   // > 1.0 → only +Inf
        assertEquals(1, h.cumulativeCount(0)); // le=0.01
        assertEquals(2, h.cumulativeCount(1)); // le=0.1  (cumulative)
        assertEquals(2, h.cumulativeCount(2)); // le=1.0
        assertEquals(3, h.count());            // +Inf
        assertTrue(Math.abs(h.sum() - 5.055) < 1e-9);
    }
}
