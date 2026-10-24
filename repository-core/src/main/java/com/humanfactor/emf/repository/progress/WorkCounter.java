package com.humanfactor.emf.repository.progress;

/**
 * Where a long operation counts what it has finished — the tier-free seam a progress bar is driven from.
 *
 * <h2>Why this is in core and not beside {@code ProgressSink}</h2>
 *
 * <p>{@code client.progress.ProgressSink} is the <em>words</em>: a task, a detail line, a denominator, phrased
 * for whoever is waiting. It lives in the client because phrasing is a frontend's business. This is the
 * <em>counting</em>, and it has to live here because the work being counted does not: the decode that dominates
 * a large checkout is {@code server.codec.BinaryVersionCodec}'s, and <b>{@code repository-server} does not
 * depend on {@code repository-client}</b> — ADR 0001, the rule that keeps the client SDK from importing
 * {@code server} and sends the in-process binding off to {@code cli}. A sink passed down from the client could
 * not reach the loop that knows the number.
 *
 * <p>So the split is along the dependency edge <em>and</em> along the responsibility: the server says how many
 * and how far, the client says what to call it. {@code ProgressSink.counting} is the one adapter between them,
 * and it is on the client side because that is the side that may see both.
 *
 * <h2>Numbers only, deliberately</h2>
 *
 * <p>There is no {@code begin(String task, …)} here and there must not be. A server-tier class inventing a
 * user-facing phrase would be a string nobody can translate, reword or shorten for a status bar, written by the
 * layer furthest from the person reading it. The denominator is a fact the blob states; the label is not.
 *
 * <h2>Everything is a no-op by default</h2>
 *
 * <p>{@link #NONE} overrides nothing, which is what lets a producer call {@link #expecting} and {@link #worked}
 * unconditionally rather than guarding each one, and lets an operation nobody is watching pay a virtual call
 * that returns. {@code ProgressSink.NONE} and {@code Tracer.NOOP} are the same arrangement for the same reason:
 * the alternative is a null check at every call site and the one somebody forgets throws from inside the
 * instrumentation.
 *
 * <h2>Threading, and what a producer may assume</h2>
 *
 * <p>Called on whichever thread does the work. A counter is <b>not</b> required to be thread-safe and a producer
 * must not call it from two threads at once; the decode is single-threaded and so is every caller today. What a
 * producer may assume is that a counter does not throw — the client's adapter guards the sink it wraps, for the
 * reason {@code ProgressSink.guarded} gives: a progress bar that throws must not turn a completed checkout into
 * a failed one.
 */
public interface WorkCounter {

    /** Counts nothing. The default everywhere, so reporting is opt-in and costs nothing when off. */
    WorkCounter NONE = new WorkCounter() {
        @Override
        public String toString() {
            return "WorkCounter.NONE";
        }
    };

    /**
     * States the denominator, once the work knows it.
     *
     * <p>Called before the first {@link #worked}, and at most once per task. A producer that cannot know the
     * total does not call this at all rather than passing a guess: {@code ProgressSink.UNKNOWN} is the honest
     * answer on the other side of the adapter, and its own note argues why — a bar that invents a percentage is
     * wrong in a way the reader cannot detect.
     *
     * @param units how many units {@link #worked} will report in all
     */
    default void expecting(int units) {
    }

    /** Reports {@code units} more units finished. */
    default void worked(int units) {
    }
}
