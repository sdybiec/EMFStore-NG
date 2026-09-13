package com.humanfactor.emf.repository.client.progress;

import java.util.Objects;

/**
 * Where a long client operation says what it is doing — the toolkit-free seam each frontend binds its own way.
 *
 * <h2>Why a seam and not a monitor</h2>
 * The workbench would bind this to an Eclipse {@code IProgressMonitor}, a CLI to a line it rewrites, the browser
 * to an event. None of those types can appear in the client tier, for the same reason {@code UiExecutor} exists
 * and names no toolkit: the tier is shared by three frontends and transpiled for one of them. This is that seam
 * for progress, and its argument is {@code UiExecutor}'s argument unchanged.
 *
 * <h2>Everything is a no-op by default</h2>
 * A sink that renders only a label is a legitimate sink, and so is one that renders nothing. So every method has
 * an empty default and {@link #NONE} overrides none of them — which is what lets a producer call {@code begin},
 * {@code worked} and {@code done} unconditionally instead of guarding each one, and lets a client nobody is
 * watching pay nothing. The same reason {@code IncidentRecorder.OFF} exists: the alternative is a null check at
 * every call site, and the one somebody forgets throws from inside the diagnostics.
 *
 * <p><b>Defaults here are empty, never throwing.</b> {@code RepositoryGateway}'s note argues at length that a
 * throwing default is a decision about <em>reduced implementations</em> and must not be reachable by accident;
 * that is the opposite case. Ignoring a step is the correct behaviour of a sink, not a capability it lacks.
 *
 * <h2>Honest indeterminate</h2>
 * {@link #UNKNOWN} is a real answer and the right one until a denominator exists. An {@code update} does not know
 * how many operations are coming until the span has been fetched, and a bar that invents a percentage for the
 * fetch is worse than a spinner: it is wrong in a way the reader cannot detect. Begin with {@code UNKNOWN} and
 * begin a second task once the number is real.
 *
 * <h2>Threading</h2>
 * Called on whichever thread does the work, which is not the UI thread — that is the point of moving the work.
 * A binding marshals to its own loop if it needs to; Eclipse's {@code IProgressMonitor} from
 * {@code IRunnableWithProgress} already does.
 */
public interface ProgressSink {

    /** No denominator yet, and saying so. */
    int UNKNOWN = -1;

    /** Renders nothing. The default for every client, so that reporting is opt-in and costs nothing when off. */
    ProgressSink NONE = new ProgressSink() {
        @Override
        public String toString() {
            return "ProgressSink.NONE";
        }
    };

    /**
     * Starts a task.
     *
     * @param task  what is happening, in the user's words
     * @param total the number of units {@link #worked} will report in all, or {@link #UNKNOWN}
     */
    default void begin(String task, int total) {
    }

    /** Names the step now running — the detail line under the task. */
    default void step(String detail) {
    }

    /** Reports {@code units} more units of the total done. */
    default void worked(int units) {
    }

    /** The task is over, however it ended. Producers call this from a {@code finally}. */
    default void done() {
    }

    /**
     * A sink whose exceptions cannot escape into the operation it is describing.
     *
     * <p>Applied where a sink is <em>accepted</em>, so a producer never has to wrap its own reporting calls and
     * cannot forget to. A progress bar that throws must not turn a recoverable commit into a failed one — the
     * rule every listener in this client follows, and the one {@code ClientHealth} states as <em>a diagnostic
     * that destroys the thing it was reporting on is worse than none</em>.
     */
    static ProgressSink guarded(ProgressSink sink) {
        if (sink == null || sink == NONE || sink instanceof Guarded) {
            return sink == null ? NONE : sink;
        }
        return new Guarded(sink);
    }

    /** The wrapper {@link #guarded} installs; package-private so the only way to get one is through that call. */
    final class Guarded implements ProgressSink {

        private final ProgressSink delegate;

        private Guarded(ProgressSink delegate) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
        }

        private void swallowing(Runnable report) {
            try {
                report.run();
            } catch (RuntimeException | Error reportingFailed) {
                // Deliberately including Error: a sink backed by a disposed widget can throw one, and the work
                // being described is the user's, not this class's, to lose.
            }
        }

        @Override
        public void begin(String task, int total) {
            swallowing(() -> delegate.begin(task, total));
        }

        @Override
        public void step(String detail) {
            swallowing(() -> delegate.step(detail));
        }

        @Override
        public void worked(int units) {
            swallowing(() -> delegate.worked(units));
        }

        @Override
        public void done() {
            swallowing(() -> delegate.done());
        }

        @Override
        public String toString() {
            return "guarded(" + delegate + ")";
        }
    }
}
