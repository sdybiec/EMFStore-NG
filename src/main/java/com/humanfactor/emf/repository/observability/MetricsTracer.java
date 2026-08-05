package com.humanfactor.emf.repository.observability;

import com.humanfactor.emf.repository.tracing.Span;
import com.humanfactor.emf.repository.tracing.Tracer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Turns the PROD-07 tracing spans into Prometheus metrics (production-readiness PROD-08): every span's
 * duration feeds a per-operation latency {@link Histogram}, and every recorded error bumps a per-operation
 * counter. This is where the alerting signals come from — {@code commit} latency, {@code commit.criticalSection}
 * (latch + lock wait), {@code cipher.seal} latency, error rates — derived for free from the instrumentation
 * already in place, with no second pass over the hot path.
 *
 * <p>It is a <b>decorator</b>: it wraps a delegate {@link Tracer} (default {@link Tracer#NOOP}), so a deployer
 * can record metrics <i>and</i> export spans to OpenTelemetry from the same instrumentation —
 * {@code new MetricsTracer(otelTracer)}. Expose the accumulated metrics via {@link #export} from the
 * {@code /metrics} handler.
 */
public final class MetricsTracer implements Tracer {

    /** The metric families this tracer exposes. */
    public static final String DURATION_METRIC = "vellum_operation_duration_seconds";
    public static final String ERRORS_METRIC = "vellum_operation_errors_total";

    private static final double NANOS_PER_SECOND = 1_000_000_000.0;

    private final Tracer delegate;
    private final LongSupplier nanoClock;
    private final Map<String, Histogram> durations = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> errors = new ConcurrentHashMap<>();

    public MetricsTracer() {
        this(Tracer.NOOP);
    }

    public MetricsTracer(Tracer delegate) {
        this(delegate, System::nanoTime);
    }

    /** Test seam: inject a deterministic nanosecond clock. */
    MetricsTracer(Tracer delegate, LongSupplier nanoClock) {
        this.delegate = delegate;
        this.nanoClock = nanoClock;
    }

    @Override
    public Span start(String name) {
        Span inner = delegate.start(name);
        long startNanos = nanoClock.getAsLong();
        return new Span() {
            private boolean ended;

            @Override
            public Span attribute(String key, String value) {
                inner.attribute(key, value);
                return this;
            }

            @Override
            public Span attribute(String key, long value) {
                inner.attribute(key, value);
                return this;
            }

            @Override
            public void recordError(Throwable error) {
                errors.computeIfAbsent(name, k -> new AtomicLong()).incrementAndGet();
                inner.recordError(error);
            }

            @Override
            public void end() {
                if (!ended) {
                    ended = true;
                    double seconds = (nanoClock.getAsLong() - startNanos) / NANOS_PER_SECOND;
                    durations.computeIfAbsent(name, k -> new Histogram()).observe(seconds);
                    inner.end();
                }
            }
        };
    }

    /** Writes the accumulated latency histograms and error counters into {@code exporter}. */
    public void export(PrometheusExporter exporter) {
        if (!durations.isEmpty()) {
            exporter.histogram(DURATION_METRIC, "Traced operation duration in seconds", "operation", durations);
        }
        if (!errors.isEmpty()) {
            Map<String, Number> byOp = new ConcurrentHashMap<>();
            errors.forEach((op, n) -> byOp.put(op, n.get()));
            exporter.counter(ERRORS_METRIC, "Traced operations that recorded an error", "operation", byOp);
        }
    }

    /** The latency histogram for an operation (e.g. {@code "commit"}), or {@code null} if none seen yet. */
    public Histogram durationOf(String operation) {
        return durations.get(operation);
    }

    /** The error count for an operation. */
    public long errorsOf(String operation) {
        AtomicLong n = errors.get(operation);
        return n == null ? 0 : n.get();
    }
}
