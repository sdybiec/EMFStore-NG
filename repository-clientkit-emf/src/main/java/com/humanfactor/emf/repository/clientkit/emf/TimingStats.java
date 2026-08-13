package com.humanfactor.emf.repository.clientkit.emf;

/**
 * A tiny mutable accumulator of elapsed-time samples (nanoseconds), for lightweight profiling of a hot path: it
 * keeps a running count, sum, and max, reportable as milliseconds. Not thread-safe — intended for single-threaded
 * (e.g. UI-thread) instrumentation that periodically {@link #summary summarizes} and {@link #reset resets}.
 */
public final class TimingStats {

    private long count;
    private long totalNanos;
    private long maxNanos;

    public void record(long nanos) {
        count++;
        totalNanos += nanos;
        if (nanos > maxNanos) {
            maxNanos = nanos;
        }
    }

    public long count() {
        return count;
    }

    public double averageMillis() {
        return count == 0 ? 0.0 : totalNanos / (double) count / 1_000_000.0;
    }

    public double maxMillis() {
        return maxNanos / 1_000_000.0;
    }

    public double totalMillis() {
        return totalNanos / 1_000_000.0;
    }

    public void reset() {
        count = 0;
        totalNanos = 0;
        maxNanos = 0;
    }

    /** A one-line summary, e.g. {@code "getText: n=200 avg=0.03ms max=1.20ms total=6.4ms"}. */
    public String summary(String label) {
        return String.format("%s: n=%d avg=%.3fms max=%.3fms total=%.1fms",
                label, count, averageMillis(), maxMillis(), totalMillis());
    }
}
