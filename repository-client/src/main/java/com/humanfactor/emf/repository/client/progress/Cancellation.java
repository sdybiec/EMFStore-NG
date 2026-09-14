package com.humanfactor.emf.repository.client.progress;

import java.util.Objects;

/**
 * Whether the user has asked a long operation to stop — the toolkit-free other half of {@link ProgressSink}.
 *
 * <h2>What this seam does and does not promise</h2>
 * It is {@code client-progress-and-cancellation.md} §4 options (1) and (2) together, and neither half is
 * negotiable at a call site:
 *
 * <ul>
 *   <li><b>(1) Declared safe points only.</b> The only way to consult this is
 *       {@link #stopIfRequested(SafePoint)}, which takes a constant from a closed set. {@link #requested()} is
 *       abstract because a binding has to implement it; calling it from producer code is what
 *       {@code SafePointsAreDeclaredTest} forbids, because a bare boolean is how "stop where it is safe" becomes
 *       "stop wherever the loop happened to be".</li>
 *   <li><b>(2) Stopping abandons, it never undoes.</b> Nothing here rolls anything back, and no safe point is
 *       declared at a place where something would need to be. The control a frontend draws over this says
 *       <em>Stop waiting</em>, not <em>Cancel</em>, and {@link SafePoint#consequence()} is the sentence it shows
 *       afterwards.</li>
 * </ul>
 *
 * <p>What it deliberately is not is §4's option (3), interrupt: there is no path from here into the transport or
 * into {@code SyncRetry}'s sleeper, and a request made during a round trip is noticed at the next safe point or
 * not at all. That is a larger commitment and should not be made on the strength of a button label.
 *
 * <h2>Off by default</h2>
 * {@link #NONE} for the same reason as {@code ProgressSink.NONE} and {@code IncidentRecorder.OFF}: producers
 * call {@code stopIfRequested} unconditionally, a client nobody is watching pays one virtual call returning
 * false, and there is no null check for somebody to forget.
 *
 * <h2>Threading</h2>
 * {@link #requested()} is read on the working thread and written by whatever the user pressed, which is another
 * thread. A binding is responsible for making its own flag visible across that boundary; the Eclipse binding
 * reads {@code IProgressMonitor.isCanceled()}, which is documented safe from the forked thread.
 */
public interface Cancellation {

    /** Never requested. The default for every client, so consulting it costs nothing when nobody can ask. */
    Cancellation NONE = new Cancellation() {
        @Override
        public boolean requested() {
            return false;
        }

        @Override
        public String toString() {
            return "Cancellation.NONE";
        }
    };

    /**
     * Whether a stop has been asked for.
     *
     * <p>Implemented by bindings, not called by producers — see the class note. The guard that enforces that is
     * a source scan rather than a language feature, because an interface cannot hide the method its
     * implementations must override.
     */
    boolean requested();

    /**
     * Stops here if the user has asked to, and says where "here" was.
     *
     * @param point the declared safe point this call sits at — see {@link SafePoint} for what makes one safe
     * @throws OperationAbandoned if a stop has been requested. Producers do not catch it: the throw is what
     *         carries the stop out past the rest of the operation, which is the only reason stopping between two
     *         attachment uploads is safe at all.
     */
    default void stopIfRequested(SafePoint point) {
        Objects.requireNonNull(point, "point");
        if (requested()) {
            throw new OperationAbandoned(point);
        }
    }

    /**
     * The working thread's own interrupt flag — a command-line frontend's stop button.
     *
     * <p>A headless CLI has no cancel widget, and no portable way to hear <kbd>Ctrl-C</kbd>: signal handling is
     * not standard API, and a shutdown hook fires when the JVM is already leaving, which is far too late to stop
     * at a safe point. What a host <em>can</em> do portably is run the command on a thread and interrupt it, so
     * the interrupt is the press, and this is the binding.
     *
     * <p>Read on whichever thread is doing the work, which is the thread the {@link #requested()} contract names
     * and the one a host would interrupt. It never fires spuriously: an interrupted thread in the middle of a
     * sync is one a host has asked to stop.
     *
     * <p>It does <b>not</b> clear the flag. Whoever set it may have meant more than stopping this one wait —
     * shutdown, usually — and a source that consumed the interrupt while answering a question about it would
     * leave the next blocking call unaware that anything had been asked.
     */
    static Cancellation onInterrupt() {
        return new Cancellation() {
            @Override
            public boolean requested() {
                return Thread.currentThread().isInterrupted();
            }

            @Override
            public String toString() {
                return "Cancellation.onInterrupt()";
            }
        };
    }

    /**
     * A source whose own failure cannot stop the work it is watching.
     *
     * <p>Applied where a {@code Cancellation} is <em>accepted</em>, so a producer never has to wrap its own
     * checks. The fallback is deliberately <b>not requested</b>: a stop nobody asked for is the one outcome
     * worse than a stop button that has broken, and this client's standing rule is that a diagnostic must not
     * destroy the thing it reports on. A disposed progress dialog throwing from {@code isCanceled()} must leave
     * the commit running, not abandon it.
     */
    static Cancellation guarded(Cancellation source) {
        if (source == null || source == NONE || source instanceof Guarded) {
            return source == null ? NONE : source;
        }
        return new Guarded(source);
    }

    /** The wrapper {@link #guarded} installs; the only way to get one is through that call. */
    final class Guarded implements Cancellation {

        private final Cancellation delegate;

        private Guarded(Cancellation delegate) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
        }

        @Override
        public boolean requested() {
            try {
                return delegate.requested();
            } catch (RuntimeException | Error askingFailed) {
                // Including Error for the same reason ProgressSink.Guarded does: a source backed by a disposed
                // widget can throw one, and the work being watched is the user's, not this class's, to lose.
                return false;
            }
        }

        @Override
        public String toString() {
            return "guarded(" + delegate + ")";
        }
    }
}
