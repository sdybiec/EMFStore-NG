package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.progress.Cancellation;
import com.humanfactor.emf.repository.client.progress.OperationAbandoned;
import com.humanfactor.emf.repository.client.progress.SafePoint;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stopping a retry loop at its declared safe point.
 *
 * <h2>Why it throws instead of returning false</h2>
 * {@code Budget.pause} already has a "stop early" return — false, for an interrupt — and every caller answers it
 * the same way: {@code break} out of the loop, into {@code recordRetriesExhausted} and a
 * {@link SyncNotConvergedException}. A deliberate stop routed down that path would be reported to the user as a
 * sync that <em>did not converge</em> and counted as a retry exhaustion that never happened. The tests below
 * assert the throw and, in the loop that follows it, the type the caller actually sees.
 */
class SyncRetryStopsBetweenAttemptsTest {

    /** A stop the test can flip, which is the shape a real one has: written by the thread the user pressed on. */
    private static final class Button implements Cancellation {
        private final AtomicBoolean pressed = new AtomicBoolean();

        void press() {
            pressed.set(true);
        }

        @Override
        public boolean requested() {
            return pressed.get();
        }
    }

    private static SyncRetry quick(SyncRetry.Sleeper sleeper) {
        return SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(10), Duration.ofMillis(40))
                .withSleeper(sleeper);
    }

    @Test
    void aStopAskedForBeforeTheWaitAbandonsRatherThanWaiting() {
        List<Duration> slept = new ArrayList<>();
        Button button = new Button();
        button.press();
        SyncRetry.Budget budget = quick(slept::add).stoppableBy(button).begin();
        budget.attempted();

        OperationAbandoned abandoned = assertThrows(OperationAbandoned.class,
                () -> budget.pause(SyncWait.Cause.headMoved("push", "mine")));

        assertEquals(SafePoint.BETWEEN_RETRY_ATTEMPTS, abandoned.safePoint());
        assertEquals(List.of(), slept, "a stop already asked for must not buy one more wait first");
    }

    /**
     * The press arrives mid-wait, which is the case this exists for: the wait is where a contended client spends
     * its time, so it is where the button will be pressed.
     */
    @Test
    void aStopAskedForDuringTheWaitIsNoticedOnWakingRatherThanAnAttemptLater() {
        Button button = new Button();
        SyncRetry.Budget budget = quick(delay -> button.press()).stoppableBy(button).begin();
        budget.attempted();

        assertThrows(OperationAbandoned.class, () -> budget.pause(SyncWait.Cause.headMoved("push", "mine")),
                "noticing only at the next pause would spend a whole further attempt on work the user stopped");
    }

    @Test
    void anUnpressedButtonChangesNothing() {
        List<Duration> slept = new ArrayList<>();
        SyncRetry.Budget budget = quick(slept::add).stoppableBy(new Button()).begin();
        budget.attempted();

        assertTrue(budget.pause(SyncWait.Cause.headMoved("push", "mine")));
        assertEquals(1, slept.size(), "the wait was taken as usual");
    }

    /**
     * The immediate-attempts shape has no wait to interrupt, and still honours a stop.
     *
     * <p>Its {@code pause} returns early on a zero backoff, so a check written after that return would be
     * unreachable for exactly the policy a caller picks when they expect no contention — and therefore the one
     * whose stop button would be dead without anyone noticing.
     */
    @Test
    void aPolicyWithNoBackoffStillStops() {
        Button button = new Button();
        button.press();
        SyncRetry.Budget budget = SyncRetry.immediateAttempts(5).stoppableBy(button).begin();
        budget.attempted();

        assertThrows(OperationAbandoned.class, () -> budget.pause(SyncWait.Cause.headMoved("push", "mine")));
    }

    /**
     * Configuring the rest of the policy afterwards does not detach the stop.
     *
     * <p>The same hole the reporter had: every {@code with…} builds a fresh instance, and one that forgot to
     * carry the field would return a policy whose button is dead — a defect visible only by pressing it.
     */
    @Test
    void configuringTheRestOfThePolicyDoesNotDetachTheStop() {
        Button button = new Button();
        button.press();
        SyncRetry.Budget budget = SyncRetry.defaults()
                .stoppableBy(button)
                .withDeadline(Duration.ofSeconds(5))
                .withBackoff(Duration.ofMillis(10), Duration.ofMillis(40))
                .withSleeper(delay -> { })
                .begin();
        budget.attempted();

        assertThrows(OperationAbandoned.class, () -> budget.pause(SyncWait.Cause.headMoved("push", "mine")));
    }

    /**
     * An interrupt that arrives <em>inside</em> the sleep, with a stop bound, is an abandonment.
     *
     * <p>The route the two checks around the sleep cannot see, and the one a command line actually takes: with
     * no cancel widget the interrupt is the press, and it lands while the thread is blocked in {@code sleep}.
     * Without this the wait a user stopped returns false, and every caller answers false by breaking out into
     * {@code recordRetriesExhausted} and {@code SyncNotConvergedException}.
     */
    @Test
    void anInterruptDuringTheSleepIsAStopWhenAStopIsBound() {
        SyncRetry.Budget budget = quick(delay -> {
            throw new InterruptedException("woken");
        }).stoppableBy(Cancellation.onInterrupt()).begin();
        budget.attempted();

        try {
            assertThrows(OperationAbandoned.class, () -> budget.pause(SyncWait.Cause.headMoved("push", "mine")));
            assertTrue(Thread.currentThread().isInterrupted(), "and the flag is still set for whoever else needs it");
        } finally {
            Thread.interrupted();
        }
    }

    /**
     * The same interrupt, with no stop bound, is unchanged: a quiet false.
     *
     * <p>This is the half that makes the change above safe to make. An interrupt is not always a user stop —
     * a shutdown interrupting an SDK worker is the other case — so the new behaviour is reached only by a
     * caller that has bound a signal, and {@code Cancellation.NONE} keeps the contract every existing caller
     * was written against.
     */
    @Test
    void anInterruptWithNoStopBoundStillReturnsFalse() {
        SyncRetry.Budget budget = quick(delay -> {
            throw new InterruptedException("shutdown");
        }).begin();
        budget.attempted();

        try {
            assertFalse(budget.pause(SyncWait.Cause.headMoved("push", "mine")));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aStopSourceThatThrowsLeavesTheLoopRetrying() {
        List<Duration> slept = new ArrayList<>();
        SyncRetry.Budget budget = quick(slept::add)
                .stoppableBy(() -> {
                    throw new IllegalStateException("Widget is disposed");
                })
                .begin();
        budget.attempted();

        assertTrue(budget.pause(SyncWait.Cause.headMoved("push", "mine")),
                "a broken stop button must not abandon a sync nobody asked to abandon");
        assertEquals(1, slept.size());
    }

    @Test
    void passingNoStopSilencesAPolicyThatHadOne() {
        Button button = new Button();
        button.press();
        SyncRetry.Budget budget = quick(delay -> { }).stoppableBy(button).stoppableBy(null).begin();
        budget.attempted();

        assertTrue(budget.pause(SyncWait.Cause.headMoved("push", "mine")));
    }
}
