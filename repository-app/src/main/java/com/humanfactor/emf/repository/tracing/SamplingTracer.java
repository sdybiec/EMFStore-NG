package com.humanfactor.emf.repository.tracing;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A {@link Tracer} decorator that samples <b>whole traces</b> at a runtime-tunable rate (production-readiness
 * PROD-07) — the incident knob for tracing cost: turn sampling up to capture a problem, back down to spare the
 * collector, no restart. Wired to the mutable {@code vellum.tracing.sample-rate} config key.
 *
 * <p><b>Head-based and coherent.</b> The decision is made per trace, not per span: a span is sampled iff its
 * trace is, so a sampled trace is never missing spans and a dropped trace produces none. For a span inside a
 * trace ({@link TraceContext#current()} present) the decision is deterministic in the <b>trace id</b> — every
 * span of the same trace gets the same answer — and an upstream {@code sampled=false} (a W3C
 * {@code traceparent} that already opted out) is always honored. A dropped span returns {@link Span#NOOP},
 * which records nothing and pushes no context, exactly like an unwired tracer.
 *
 * <p>Rate: {@code 0} = off (no traces), {@code 1} = every trace, {@code N} = ~1-in-N traces.
 */
public final class SamplingTracer implements Tracer {

    private final Tracer delegate;
    private volatile int sampleRate;
    private final AtomicLong counter = new AtomicLong(); // fallback keying when no trace context is active

    public SamplingTracer(Tracer delegate, int sampleRate) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate tracer must not be null");
        }
        this.delegate = delegate;
        setSampleRate(sampleRate);
    }

    /** The current sampling rate ({@code 0} off, {@code 1} all, {@code N} ~1-in-N traces). */
    public int sampleRate() {
        return sampleRate;
    }

    /** Retunes the sampling rate at runtime; {@code >= 0}. */
    public void setSampleRate(int sampleRate) {
        if (sampleRate < 0) {
            throw new IllegalArgumentException("sample rate must be >= 0 (0 = off): " + sampleRate);
        }
        this.sampleRate = sampleRate;
    }

    @Override
    public Span start(String name) {
        return sampled() ? delegate.start(name) : Span.NOOP;
    }

    private boolean sampled() {
        int rate = sampleRate;
        if (rate <= 0) {
            return false; // tracing off
        }
        SpanContext ctx = TraceContext.current();
        if (ctx != null && !ctx.sampled()) {
            return false; // honor an upstream opt-out (W3C sampled=0) even when sampling everything locally
        }
        if (rate == 1) {
            return true; // sample everything
        }
        if (ctx == null) {
            return counter.getAndIncrement() % rate == 0; // no trace scope: fall back to a 1-in-N counter
        }
        return Math.floorMod(ctx.traceId().hashCode(), rate) == 0; // deterministic per trace → coherent
    }
}
