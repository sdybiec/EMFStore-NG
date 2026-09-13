package com.humanfactor.emf.repository.clientkit.diag;

import com.humanfactor.emf.repository.tracing.TraceContext;
import com.humanfactor.emf.repository.tracing.SpanContext;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The Sync Trace recorder (drill-down {@code vellum-rcp-developer-perspective.md} §3): an app-level wrapper that
 * runs an SDK operation inside a {@link TraceContext} scope, captures the propagated {@code traceId}, times it,
 * and appends a {@link TraceEntry} to a bounded ring buffer. No SDK change — it only wraps the action layer — so
 * it exists solely in the Developer perspective and the modeling path pays nothing.
 *
 * <p>The captured {@code traceId} is the same W3C id the client sends on the wire, so a trace row correlates with
 * the server span/audit (drill-down §5). SWT-free and headless-testable.
 *
 * <h2>Thread safety</h2>
 * The buffer is guarded by this object's monitor and the readers copy under it, because the actions being traced
 * no longer all run on one thread. They used to: every {@code traced} call came from a command handler on the SWT
 * display thread, so an unsynchronized {@link ArrayDeque} was correct by accident of its callers. The moment a
 * handler runs its server call on a worker thread — which is what it must do to stop freezing the workbench — a
 * background {@code append} races the Sync Trace view's {@code entries()} on the display thread, and an
 * {@code ArrayDeque} resized mid-iteration is not a diagnostic, it is a second bug on top of the one being traced.
 *
 * <p>The lock is held only around the buffer, never around {@code action.get()} — a recorder that serialized the
 * operations it observes would change the behaviour it exists to report on.
 */
public final class DiagnosticsRecorder {

    private static final int DEFAULT_CAPACITY = 200;

    private final int capacity;
    private final TimeSource clock;
    private final Deque<TraceEntry> buffer = new ArrayDeque<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private long seq;

    public DiagnosticsRecorder() {
        this(DEFAULT_CAPACITY, TimeSource.systemClock());
    }

    public DiagnosticsRecorder(int capacity, TimeSource clock) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1: " + capacity);
        }
        this.capacity = capacity;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Run {@code action} inside a fresh trace scope, recording its timing, {@code traceId}, and summarized
     * outcome. On success the entry's status is {@code summarize.apply(result)}; on a thrown exception the entry
     * is marked ERROR (with the message as detail) and the exception is rethrown.
     */
    public <T> T around(String op, String projectId, Supplier<T> action, Function<T, String> summarize) {
        return aroundVersioned(op, projectId, null, action, summarize, result -> null);
    }

    /**
     * Like {@link #around} but for an operation that lands a new version: {@code fromVersion} is the base the change
     * applied onto (known before the action), and {@code toVersionOf} extracts the version the successful result
     * produced ({@code null} when it did not move the head). The recorded {@link TraceEntry} carries the
     * {@code fromVersion}→{@code toVersion} range, so the Developer perspective can jump from the row to the exact
     * change package it sent (drill-down §5). On a thrown exception the entry is ERROR with no {@code toVersion}.
     */
    public <T> T aroundVersioned(String op, String projectId, String fromVersion,
                                 Supplier<T> action, Function<T, String> summarize, Function<T, String> toVersionOf) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(summarize, "summarize");
        Objects.requireNonNull(toVersionOf, "toVersionOf");
        try (TraceContext.Scope scope = TraceContext.begin(null)) {
            long start = clock.nowMillis();
            SpanContext span = TraceContext.current();
            String traceId = span == null ? null : span.traceId();
            try {
                T result = action.get();
                append(op, projectId, traceId, start, summarize.apply(result), false, null,
                        fromVersion, toVersionOf.apply(result));
                return result;
            } catch (RuntimeException e) {
                append(op, projectId, traceId, start, "ERROR", true, e.getMessage(), fromVersion, null);
                throw e;
            }
        }
    }

    /** The recorded entries, oldest first (immutable copy). */
    public List<TraceEntry> entries() {
        synchronized (this) {
            return List.copyOf(buffer);
        }
    }

    public void clear() {
        synchronized (this) {
            buffer.clear();
        }
    }

    /** Export the trace as NDJSON (one JSON object per line) for a bug report. */
    public String toNdjson() {
        StringBuilder out = new StringBuilder();
        for (TraceEntry e : entries()) {
            out.append('{')
                    .append("\"seq\":").append(e.seq()).append(',')
                    .append("\"startMillis\":").append(e.startMillis()).append(',')
                    .append("\"durationMillis\":").append(e.durationMillis()).append(',')
                    .append("\"op\":").append(json(e.op())).append(',')
                    .append("\"projectId\":").append(json(e.projectId())).append(',')
                    .append("\"traceId\":").append(json(e.traceId())).append(',')
                    .append("\"status\":").append(json(e.status())).append(',')
                    .append("\"error\":").append(e.error()).append(',')
                    .append("\"detail\":").append(json(e.detail())).append(',')
                    .append("\"fromVersion\":").append(json(e.fromVersion())).append(',')
                    .append("\"toVersion\":").append(json(e.toVersion()))
                    .append('}').append('\n');
        }
        return out.toString();
    }

    public void addChangeListener(Runnable listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void append(String op, String projectId, String traceId, long start,
                        String status, boolean error, String detail, String fromVersion, String toVersion) {
        long duration = clock.nowMillis() - start;
        synchronized (this) {
            buffer.addLast(new TraceEntry(seq++, start, duration, op, projectId, traceId, status, error, detail,
                    fromVersion, toVersion));
            while (buffer.size() > capacity) {
                buffer.removeFirst();
            }
        }
        // Outside the lock: a listener marshals onto a UI thread, and one that blocked while this monitor was held
        // would stall every other thread trying to record — the trace holding up the work it is describing.
        for (Runnable listener : listeners) {
            listener.run();
        }
    }

    private static String json(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
