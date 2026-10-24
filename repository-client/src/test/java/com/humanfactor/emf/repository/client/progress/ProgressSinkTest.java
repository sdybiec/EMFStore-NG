package com.humanfactor.emf.repository.client.progress;

import com.humanfactor.emf.repository.progress.WorkCounter;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The progress seam: the null object costs nothing, and a sink that throws cannot take the work down with it. */
class ProgressSinkTest {

    /** Records what it was told, so a producer's reporting can be asserted rather than eyeballed. */
    static final class Recording implements ProgressSink {
        final List<String> calls = new ArrayList<>();

        @Override public void begin(String task, int total) {
            calls.add("begin:" + task + ":" + total);
        }

        @Override public void step(String detail) {
            calls.add("step:" + detail);
        }

        @Override public void worked(int units) {
            calls.add("worked:" + units);
        }

        @Override public void done() {
            calls.add("done");
        }
    }

    @Test void theNullObjectAcceptsEveryCallAndRendersNothing() {
        // Asserted because it is what lets a producer call begin/worked/done unconditionally. If NONE could
        // throw — on a null task name, say — every call site would need the guard the null object exists to
        // remove, and the one somebody forgot would throw from inside the progress reporting.
        ProgressSink.NONE.begin(null, ProgressSink.UNKNOWN);
        ProgressSink.NONE.step(null);
        ProgressSink.NONE.worked(1);
        ProgressSink.NONE.done();
    }

    @Test void guardingTheNullObjectDoesNotWrapIt() {
        assertSame(ProgressSink.NONE, ProgressSink.guarded(ProgressSink.NONE));
        assertSame(ProgressSink.NONE, ProgressSink.guarded(null), "a missing sink is the null object, not a wrapper");
    }

    @Test void guardingIsNotDoneTwice() {
        ProgressSink once = ProgressSink.guarded(new Recording());
        assertSame(once, ProgressSink.guarded(once), "re-guarding an already guarded sink returns it unchanged");
    }

    /**
     * The property the whole seam rests on: a progress bar that throws must not turn a recoverable commit into a
     * failed one. The rule every listener in this client follows, and the one {@code ClientHealth} states as
     * <em>a diagnostic that destroys the thing it was reporting on is worse than none</em>.
     */
    @Test void aSinkThatThrowsOnEveryCallCannotReachTheProducer() {
        ProgressSink hostile = ProgressSink.guarded(new ProgressSink() {
            @Override public void begin(String task, int total) {
                throw new IllegalStateException("begin");
            }

            @Override public void step(String detail) {
                throw new IllegalStateException("step");
            }

            @Override public void worked(int units) {
                throw new IllegalStateException("worked");
            }

            @Override public void done() {
                throw new IllegalStateException("done");
            }
        });

        hostile.begin("task", 3);
        hostile.step("a");
        hostile.worked(1);
        hostile.done();
    }

    /**
     * Including an {@link Error}, deliberately.
     *
     * <p>A sink backed by a disposed SWT widget throws {@code SWTError}, not an exception, and the work being
     * described is the user's commit rather than this class's. Catching {@code Error} is the wrong default almost
     * everywhere, which is why it is asserted here rather than left to a reader to notice.
     */
    @Test void evenAnErrorFromTheSinkDoesNotEscape() {
        ProgressSink hostile = ProgressSink.guarded(new ProgressSink() {
            @Override public void worked(int units) {
                throw new StackOverflowError("a disposed widget");
            }
        });

        hostile.worked(1);
    }

    @Test void aGuardedSinkStillDeliversEverythingToTheOneItWraps() {
        // Without this the guard could be "swallow everything" and every assertion above would still pass.
        Recording recording = new Recording();
        ProgressSink guarded = ProgressSink.guarded(recording);

        guarded.begin("Uploading", 2);
        guarded.step("abc");
        guarded.worked(1);
        guarded.done();

        assertEquals(List.of("begin:Uploading:2", "step:abc", "worked:1", "done"), recording.calls);
    }

    @Test void unknownIsADistinctAnswerRatherThanZero() {
        // A producer that does not yet know its total must be able to say so, and "0" is a different claim — it
        // says there is nothing to do, which renders as an instantly complete bar over work that has not started.
        assertTrue(ProgressSink.UNKNOWN < 0, "UNKNOWN cannot be confused with a real count");
    }

    @Test void countingBeginsOnceTheDenominatorArrivesRatherThanAtTheStart() {
        // The ordering the adapter exists for (S-09, T-14.45). A decode learns its element count part-way in —
        // it is read out of the blob after the task has begun — so beginning eagerly would mean beginning with
        // UNKNOWN and then beginning again with the real number, which renders as a bar that restarts.
        Recording recording = new Recording();
        WorkCounter counter = ProgressSink.counting("Reading the project", recording);

        assertEquals(List.of(), recording.calls, "nothing is announced before the work says anything");

        counter.expecting(500);
        counter.worked(100);

        assertEquals(List.of("begin:Reading the project:500", "worked:100"), recording.calls);
    }

    @Test void andCountingWithoutATotalIsHonestlyIndeterminate() {
        // A producer that counts and never states a total: the units still have to reach the sink, and the task
        // still has to begin, or a wait shows nothing at all. UNKNOWN is what this class's own note calls the
        // right answer until a denominator exists.
        Recording recording = new Recording();
        WorkCounter counter = ProgressSink.counting("Reading the project", recording);

        counter.worked(7);

        assertEquals(List.of("begin:Reading the project:" + ProgressSink.UNKNOWN, "worked:7"), recording.calls);
    }

    @Test void andBeginsOnlyOnceHoweverOftenTheTotalIsRestated() {
        Recording recording = new Recording();
        WorkCounter counter = ProgressSink.counting("Reading the project", recording);

        counter.expecting(500);
        counter.expecting(900);
        counter.worked(1);

        assertEquals(List.of("begin:Reading the project:500", "worked:1"), recording.calls,
                "a second denominator is a second task to a binding, and one wait is one task");
    }

    @Test void andACounterCannotBreakTheWorkItIsCounting() {
        // The guard applied where the counter is handed out, so a producer never wraps its own reporting calls.
        // A decode that threw because a progress bar did is the failure ProgressSink.guarded exists to prevent.
        WorkCounter counter = ProgressSink.counting("Reading the project", new ProgressSink() {
            @Override
            public void begin(String task, int total) {
                throw new IllegalStateException("the widget was disposed");
            }

            @Override
            public void worked(int units) {
                throw new IllegalStateException("the widget was disposed");
            }
        });

        counter.expecting(10);
        counter.worked(1);
    }
}
