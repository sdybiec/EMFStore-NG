package com.humanfactor.emf.repository.tracing;

/**
 * One traced operation (production-readiness PROD-07): a timed unit of work — a commit, a critical section, a
 * cipher seal — carrying attributes and, if it failed, the error. A {@link Tracer} starts spans; the caller
 * ends each one, ideally with try-with-resources since {@link #close()} calls {@link #end()}.
 *
 * <p>This is a JDK-only seam. The default {@link #NOOP} does nothing, so the core traces for free and a
 * deployer supplies a real {@link Tracer} (e.g. an OpenTelemetry adapter) to export spans — exactly as the
 * SLF4J logging binding is supplied at deploy time.
 */
public interface Span extends AutoCloseable {

    /** Adds a string attribute (a tag) to this span. Returns {@code this} for chaining. */
    Span attribute(String key, String value);

    /** Adds a numeric attribute to this span. */
    Span attribute(String key, long value);

    /** Records that this span's operation failed with {@code error}. */
    void recordError(Throwable error);

    /** Ends the span, fixing its duration. Idempotent. */
    void end();

    @Override
    default void close() {
        end();
    }

    /** A span that records nothing — the default when no tracer is wired. */
    Span NOOP = new Span() {
        @Override
        public Span attribute(String key, String value) {
            return this;
        }

        @Override
        public Span attribute(String key, long value) {
            return this;
        }

        @Override
        public void recordError(Throwable error) {
        }

        @Override
        public void end() {
        }
    };
}
