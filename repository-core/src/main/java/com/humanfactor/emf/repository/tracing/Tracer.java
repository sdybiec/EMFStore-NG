package com.humanfactor.emf.repository.tracing;

/**
 * The tracing seam (production-readiness PROD-07): starts {@link Span}s for the operations Vellum wants
 * visible across a distributed request — commit and its critical-section phases, checkout, getChanges, cipher
 * seals. Spans nest under the {@link TraceContext#current() current} span context, so one trace stitches
 * together across the fleet and correlates with the PROD-03 log ids.
 *
 * <p>The default {@link #NOOP} is a JDK-only no-op: the core is instrumented for free and a deployer supplies
 * a real tracer — e.g. a thin OpenTelemetry adapter exporting to an OTLP collector — exactly as the SLF4J
 * logging binding is supplied at deploy time. See {@code docs/tracing.md}.
 */
@FunctionalInterface
public interface Tracer {

    /**
     * Starts a span named {@code name} as a child of the current trace context, and enters the child context
     * for the duration (the caller ends the span to restore the parent). Implementations should read
     * {@link TraceContext#current()} for the parent and push {@link TraceContext} the child.
     */
    Span start(String name);

    /** A tracer that records nothing — the default when none is wired. */
    Tracer NOOP = name -> Span.NOOP;
}
