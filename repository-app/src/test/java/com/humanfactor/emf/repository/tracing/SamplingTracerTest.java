package com.humanfactor.emf.repository.tracing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Head-based trace sampling: the rate gates whole traces, the decision is coherent, and it retunes live. */
class SamplingTracerTest {

    private final AtomicInteger delegated = new AtomicInteger();
    private final Tracer counting = name -> {
        delegated.incrementAndGet();
        return Span.NOOP;
    };

    @AfterEach
    void clearContext() {
        TraceContext.set(null);
    }

    @Test
    void rateZeroSamplesNothing() {
        SamplingTracer tracer = new SamplingTracer(counting, 0);
        tracer.start("a");
        tracer.start("b");
        assertEquals(0, delegated.get(), "rate 0 → tracing off, delegate never called");
    }

    @Test
    void rateOneSamplesEverything() {
        SamplingTracer tracer = new SamplingTracer(counting, 1);
        tracer.start("a");
        tracer.start("b");
        assertEquals(2, delegated.get());
    }

    @Test
    void everySpanOfOneTraceGetsTheSameDecision() {
        SamplingTracer tracer = new SamplingTracer(counting, 3);
        TraceContext.set(new SpanContext("a".repeat(32), "b".repeat(16), true));
        // Three spans of the SAME trace → coherent: all sampled or all dropped, never a partial trace.
        tracer.start("root");
        tracer.start("child1");
        tracer.start("child2");
        int n = delegated.get();
        assertTrue(n == 0 || n == 3, "a trace is sampled whole or not at all, got " + n);
    }

    @Test
    void honorsAnUpstreamOptOutEvenAtRateOne() {
        SamplingTracer tracer = new SamplingTracer(counting, 1);
        TraceContext.set(new SpanContext("c".repeat(32), "d".repeat(16), false)); // W3C sampled=0
        tracer.start("a");
        assertEquals(0, delegated.get(), "an upstream sampled=0 is honored");
    }

    @Test
    void retunesTheRateLive() {
        SamplingTracer tracer = new SamplingTracer(counting, 0);
        tracer.start("a");
        assertEquals(0, delegated.get());

        tracer.setSampleRate(1); // operator turns tracing on live
        assertEquals(1, tracer.sampleRate());
        tracer.start("b");
        assertEquals(1, delegated.get());

        assertThrows(IllegalArgumentException.class, () -> tracer.setSampleRate(-1));
    }
}
