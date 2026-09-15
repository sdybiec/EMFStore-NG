package com.humanfactor.emf.repository.it.example;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConvergenceSignal} — and specifically the interleaving that made
 * {@code EditingDomainSyncOverJettyTest} fail about once in a few hundred CI runs.
 *
 * <h2>Driving a race without a race</h2>
 * The defect needed two timings to align: the driving thread slow to publish its next expectation, and the
 * poller sitting between evaluating a condition and counting down. Reproducing that by waiting is not a test,
 * it is a lottery — widening the poller's window by 40ms locally did not hit it.
 *
 * <p>But the defect is not really about timing. It is about <b>which latch a callback is allowed to release</b>,
 * and that is decidable in one thread. The lever is that a condition is arbitrary code: letting the condition
 * publish the next expectation <em>while it is being evaluated</em> puts the driving thread's write exactly
 * where the race put it, deterministically, on every run.
 */
class ConvergenceSignalTest {

    /**
     * The regression. A callback evaluating the <em>previous</em> condition must release the previous waiter and
     * nothing else — above all not the waiter that was declared while it was running. When these were two
     * volatile fields, the countdown read the field and released the newer latch, and the next wait returned
     * without the model having converged at all.
     */
    @Test
    void aCallbackOnTheOldConditionNeverReleasesTheNewWaiter() {
        ConvergenceSignal signal = new ConvergenceSignal();
        AtomicReference<ConvergenceSignal.Waiter> next = new AtomicReference<>();

        // The first condition publishes the SECOND expectation mid-evaluation — the driving thread moving on
        // to the next step while this callback is still in flight — and then reports itself satisfied.
        ConvergenceSignal.Waiter first = signal.expect(model -> {
            next.set(signal.expect(m -> false)); // the next step's wait: its condition can never be true
            return true;
        });

        signal.offer("any state");

        // The hazard first. Releasing the wrong latch also leaves the right one pending, so asserting the
        // general "its own waiter was released" first would fail on the symptom and never name the defect.
        assertFalse(next.get().released(),
                "a callback that evaluated the PREVIOUS condition released the NEXT waiter — the next wait "
                        + "would return immediately with the model still showing the previous step, and every "
                        + "assertion after it would be read against a state the test had already moved past");
        assertTrue(first.released(),
                "the callback's own condition held, so its own waiter must be released");
    }

    @Test
    void aSatisfiedConditionReleasesItsWaiter() throws InterruptedException {
        ConvergenceSignal signal = new ConvergenceSignal();
        ConvergenceSignal.Waiter waiter = signal.expect("ready"::equals);

        signal.offer("ready");

        assertTrue(waiter.await(1, TimeUnit.SECONDS));
    }

    @Test
    void anUnsatisfiedConditionLeavesItsWaiterPending() {
        ConvergenceSignal signal = new ConvergenceSignal();
        ConvergenceSignal.Waiter waiter = signal.expect("ready"::equals);

        signal.offer("not yet");

        assertFalse(waiter.released());
    }

    /** The poller starts before the first expectation is declared, so an offer with nothing pending is normal. */
    @Test
    void anOfferWithNothingPendingIsIgnored() {
        new ConvergenceSignal().offer("state");
    }

    /** Once released, a waiter stays released — later offers on a newer expectation do not disturb it. */
    @Test
    void aReleasedWaiterIsNotDisturbedByLaterExpectations() {
        ConvergenceSignal signal = new ConvergenceSignal();
        ConvergenceSignal.Waiter first = signal.expect("a"::equals);
        signal.offer("a");

        ConvergenceSignal.Waiter second = signal.expect("b"::equals);
        signal.offer("b");

        assertTrue(first.released());
        assertTrue(second.released());
    }
}
