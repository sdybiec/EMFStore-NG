package com.humanfactor.emf.repository.protocol;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A concurrency load-shedder (production-readiness PROD-14): caps the number of requests processed
 * <b>at once</b> and refuses the overflow fast, so a connection flood or a slow-dependency backup cannot
 * exhaust the worker pool and take the node down. This is the edge protection <i>beyond</i> the windowed
 * commit quota and per-key {@link RateLimiter}: those bound a caller's <i>rate</i>; this bounds the node's
 * total <i>in-flight</i> work regardless of who sent it.
 *
 * <p>Shedding fast (a {@code 503} at admission) is healthier than queueing without bound: the client can
 * retry elsewhere, and the node stays responsive. The {@link #inFlight()} / {@link #maxConcurrent()} /
 * {@link #shed()} counters are the autoscaling signals — an orchestrator scales out on sustained saturation.
 */
public final class LoadShedder {

    private volatile int maxConcurrent;  // runtime-mutable (vellum.admission.max-concurrent)
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicLong shed = new AtomicLong();
    private final AtomicLong admitted = new AtomicLong();

    public LoadShedder(int maxConcurrent) {
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("maxConcurrent must be >= 1: " + maxConcurrent);
        }
        this.maxConcurrent = maxConcurrent;
    }

    /**
     * Retunes the concurrency cap at runtime (an operator reacting to saturation or an OOM risk). Lowering it
     * lets in-flight work above the new cap drain naturally — those releases are honored, and no new request is
     * admitted until in-flight falls below the new cap; raising it admits more at once immediately.
     */
    public void resize(int maxConcurrent) {
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("maxConcurrent must be >= 1: " + maxConcurrent);
        }
        this.maxConcurrent = maxConcurrent;
    }

    /**
     * Admits a request if in-flight work is below the cap, incrementing the in-flight count; otherwise sheds
     * it (returns {@code false}) without incrementing. Every {@code true} must be paired with a
     * {@link #release()} in a finally block.
     */
    public boolean tryAcquire() {
        while (true) {
            int current = inFlight.get();
            if (current >= maxConcurrent) {
                shed.incrementAndGet();
                return false;
            }
            if (inFlight.compareAndSet(current, current + 1)) {
                admitted.incrementAndGet();
                return true;
            }
            // lost the CAS race — re-read and retry
        }
    }

    /** Releases an admitted request. */
    public void release() {
        inFlight.decrementAndGet();
    }

    public int maxConcurrent() {
        return maxConcurrent;
    }

    /** Requests in flight right now — an autoscaling signal. */
    public int inFlight() {
        return inFlight.get();
    }

    /** Saturation in {@code [0,1]}: in-flight / cap — the ratio an HPA can target. */
    public double saturation() {
        return (double) inFlight.get() / maxConcurrent;
    }

    /** Total requests shed since start — a sustained non-zero rate means scale out. */
    public long shed() {
        return shed.get();
    }

    /** Total requests admitted since start. */
    public long admitted() {
        return admitted.get();
    }
}
