package com.humanfactor.emf.repository.tracing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A reference {@link Tracer} that records finished spans in memory (production-readiness PROD-07) — the
 * in-memory implementation of the seam, alongside {@code InMemory*} providers elsewhere. It manages the
 * {@link TraceContext} parent/child stack correctly (a started span becomes current; ending it restores its
 * parent), so it both drives tests and serves as the template for a real OpenTelemetry adapter.
 *
 * <p>A recorded span captures its name, its {@link SpanContext} (trace id + span id), its parent span id,
 * attributes, and any recorded error — enough to reconstruct the span tree of one trace.
 */
public final class RecordingTracer implements Tracer {

    /** A finished span: identity, parentage, attributes, and error (if any). */
    public static final class Recorded implements Span {
        private final String name;
        private final SpanContext context;
        private final String parentSpanId;
        private final Map<String, String> attributes = new LinkedHashMap<>();
        private final SpanContext restoreTo;
        private volatile Throwable error;
        private volatile boolean ended;

        private Recorded(String name, SpanContext context, String parentSpanId, SpanContext restoreTo) {
            this.name = name;
            this.context = context;
            this.parentSpanId = parentSpanId;
            this.restoreTo = restoreTo;
        }

        @Override
        public Span attribute(String key, String value) {
            attributes.put(key, value);
            return this;
        }

        @Override
        public Span attribute(String key, long value) {
            attributes.put(key, Long.toString(value));
            return this;
        }

        @Override
        public void recordError(Throwable error) {
            this.error = error;
        }

        @Override
        public void end() {
            if (!ended) {
                ended = true;
                TraceContext.set(restoreTo); // pop back to the parent context
            }
        }

        public String name() {
            return name;
        }

        public String traceId() {
            return context.traceId();
        }

        public String spanId() {
            return context.spanId();
        }

        public String parentSpanId() {
            return parentSpanId;
        }

        public Map<String, String> attributes() {
            return attributes;
        }

        public Throwable error() {
            return error;
        }

        public boolean ended() {
            return ended;
        }
    }

    private final List<Recorded> spans = new CopyOnWriteArrayList<>();

    @Override
    public Span start(String name) {
        SpanContext parent = TraceContext.current();
        SpanContext childContext = parent != null ? parent.child() : SpanContext.root();
        Recorded span = new Recorded(name, childContext, parent != null ? parent.spanId() : null, parent);
        TraceContext.set(childContext); // the child becomes current for its lifetime
        spans.add(span);
        return span;
    }

    /** Every span started through this tracer, in start order. */
    public List<Recorded> spans() {
        return new ArrayList<>(spans);
    }

    /** The first recorded span with the given name, or {@code null}. */
    public Recorded span(String name) {
        for (Recorded s : spans) {
            if (s.name().equals(name)) {
                return s;
            }
        }
        return null;
    }

    public void clear() {
        spans.clear();
    }
}
