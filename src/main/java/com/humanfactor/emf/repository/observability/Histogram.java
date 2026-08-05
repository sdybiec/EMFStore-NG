package com.humanfactor.emf.repository.observability;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * A fixed-bucket latency histogram (production-readiness PROD-08), the shape Prometheus needs to compute
 * percentiles — a commit-latency p99, a cipher-latency p95 — for dashboards and paging alerts. Observations
 * are recorded in whatever unit the caller uses (Vellum records <b>seconds</b>); each falls into the lowest
 * bucket whose upper bound {@code le} it does not exceed, and the running {@code sum}/{@code count} back a
 * mean.
 *
 * <p>Thread-safe and lock-free: many request threads observe concurrently while a scrape reads a consistent-
 * enough snapshot (counters are monotonic, so a scrape never sees a decrease).
 */
public final class Histogram {

    /** Prometheus-style default latency buckets, in seconds. */
    public static final double[] DEFAULT_SECONDS_BUCKETS =
            {0.001, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10};

    private final double[] upperBounds;
    private final AtomicLong[] bucketCounts; // non-cumulative counts per bucket
    private final AtomicLong count = new AtomicLong();
    private final DoubleAdder sum = new DoubleAdder();

    public Histogram() {
        this(DEFAULT_SECONDS_BUCKETS);
    }

    public Histogram(double[] upperBounds) {
        this.upperBounds = upperBounds.clone();
        this.bucketCounts = new AtomicLong[upperBounds.length];
        for (int i = 0; i < bucketCounts.length; i++) {
            bucketCounts[i] = new AtomicLong();
        }
    }

    /** Records one observation (Vellum passes elapsed seconds). Values above the top bound land in {@code +Inf}. */
    public void observe(double value) {
        count.incrementAndGet();
        sum.add(value);
        for (int i = 0; i < upperBounds.length; i++) {
            if (value <= upperBounds[i]) {
                bucketCounts[i].incrementAndGet();
                return;
            }
        }
        // above every bound → only the implicit +Inf bucket (count already incremented) holds it.
    }

    public double[] upperBounds() {
        return upperBounds.clone();
    }

    /** Cumulative count at bucket {@code i} (all observations {@code <= upperBounds[i]}) — the Prometheus form. */
    public long cumulativeCount(int i) {
        long total = 0;
        for (int b = 0; b <= i; b++) {
            total += bucketCounts[b].get();
        }
        return total;
    }

    public long count() {
        return count.get();
    }

    public double sum() {
        return sum.sum();
    }
}
