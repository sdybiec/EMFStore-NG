package com.humanfactor.emf.repository.it.example;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * "Wait until the tracking client's model satisfies this condition" — for a test whose model is mutated on a
 * background poller thread while the test thread drives the edits.
 *
 * <h2>Why this is a class and not two fields</h2>
 * It was two fields, and they raced. The waiting side published a fresh latch and a fresh condition as separate
 * writes; the poller read the condition, evaluated it, and then counted down <em>whatever latch the field held
 * by then</em>:
 *
 * <pre>
 *   poller   want = expectation        // reads the OLD condition
 *   poller   want.test(model)          // still true — the previous step's state
 *   test     converged = newLatch      // publishes the NEXT latch
 *   poller   converged.countDown()     // counts down the NEXT latch, on the OLD condition
 * </pre>
 *
 * The next wait then returned <b>immediately, without the client having converged</b>, and the test ran ahead of
 * the model it was asserting on. Downstream that surfaced as a final assertion seeing a stale state — an element
 * absent because the step that removed it was still the one the model reflected.
 *
 * <p>The fix is to make the latch and the condition <b>one value</b>, captured together. A callback that read
 * the previous expectation counts down the previous latch, which nobody is waiting on; it can no longer release
 * a later waiter. Two separate volatile fields cannot express that, however they are ordered — the pairing has
 * to be the unit that is published, which is what {@link Expectation} is.
 *
 * <h2>Why it is exercised without threads</h2>
 * The failure needed two independent timings to align (the driving thread slow to publish, and the poller
 * between its test and its countdown), so it reproduced roughly once in a few hundred CI runs and never
 * locally. But the defect itself is not about timing — it is a state-machine bug about which latch a callback
 * may release. {@code ConvergenceSignalTest} drives that interleaving by hand, in one thread, so the claim is
 * decided by construction rather than by waiting for a race to show up.
 */
final class ConvergenceSignal {

    /** One waiter's latch and the condition it is waiting for, published together or not at all. */
    private record Expectation(CountDownLatch latch, Predicate<Object> condition) {
    }

    private volatile Expectation awaiting;

    /**
     * Declares what to wait for and returns a handle to wait on. The returned handle owns its own latch, so a
     * callback still finishing against a previous expectation cannot release it.
     */
    <T> Waiter expect(Predicate<? super T> condition) {
        @SuppressWarnings("unchecked")
        Predicate<Object> erased = (Predicate<Object>) condition;
        Expectation expectation = new Expectation(new CountDownLatch(1), erased);
        awaiting = expectation;
        return new Waiter(expectation);
    }

    /**
     * Offers the current model state, from the poller thread. Releases the waiter only if the condition that was
     * published <em>with</em> that waiter's latch holds.
     */
    void offer(Object model) {
        Expectation expectation = awaiting; // one read: the latch and the condition cannot disagree
        if (expectation != null && expectation.condition().test(model)) {
            expectation.latch().countDown();
        }
    }

    /** A pending wait, bound to the condition it was declared with. */
    static final class Waiter {
        private final Expectation expectation;

        private Waiter(Expectation expectation) {
            this.expectation = expectation;
        }

        boolean await(long timeout, TimeUnit unit) throws InterruptedException {
            return expectation.latch().await(timeout, unit);
        }

        /** Whether this waiter has been released — for tests that assert a release did <em>not</em> happen. */
        boolean released() {
            return expectation.latch().getCount() == 0;
        }
    }
}
