package com.humanfactor.emf.repository.client.progress;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The stop seam: off by default, named where it stops, and unable to stop anything by failing. */
class CancellationTest {

    @Test
    void noneIsNeverRequestedAndConsultingItDoesNothing() {
        assertFalse(Cancellation.NONE.requested());
        Cancellation.NONE.stopIfRequested(SafePoint.BETWEEN_ATTACHMENT_UPLOADS); // does not throw
    }

    @Test
    void aRequestedStopThrowsCarryingTheSafePointItStoppedAt() {
        Cancellation stopped = () -> true;

        OperationAbandoned abandoned = assertThrows(OperationAbandoned.class,
                () -> stopped.stopIfRequested(SafePoint.BETWEEN_RETRY_ATTEMPTS));

        assertEquals(SafePoint.BETWEEN_RETRY_ATTEMPTS, abandoned.safePoint());
        assertEquals(SafePoint.BETWEEN_RETRY_ATTEMPTS.describe(), abandoned.getMessage(),
                "the message is the safe point's own, so the two cannot drift");
    }

    /**
     * What the user is told is the half they have to believe, so it is asserted rather than assumed present.
     *
     * <p>§4's rule is that a stop which silently means neither "stopped" nor "undone" is worse than no stop at
     * all. The consequence sentence is the part that makes it not silent.
     */
    @Test
    void everySafePointSaysWhereItStoppedAndWhatIsNowTrue() {
        for (SafePoint point : SafePoint.values()) {
            assertFalse(point.where().isBlank(), point + " does not say where it stopped");
            assertFalse(point.consequence().isBlank(), point + " does not say what is now true");
            assertTrue(point.describe().contains(point.where()) && point.describe().contains(point.consequence()),
                    point + " describes itself without one of its two halves: " + point.describe());
        }
    }

    /**
     * A stop source that throws must leave the work running.
     *
     * <p>The fallback direction is the decision: "not requested" rather than "requested". A broken button that
     * abandons the user's commit is worse than a broken button that does nothing, and this client's standing
     * rule — a diagnostic must not destroy the thing it reports on — points the same way.
     */
    @Test
    void aStopSourceThatThrowsIsTreatedAsNotRequested() {
        Cancellation broken = () -> {
            throw new IllegalStateException("Widget is disposed");
        };

        Cancellation guarded = Cancellation.guarded(broken);

        assertFalse(guarded.requested());
        guarded.stopIfRequested(SafePoint.BETWEEN_ATTACHMENT_UPLOADS); // the work carries on
        assertThrows(IllegalStateException.class, broken::requested, "and the unguarded source still throws");
    }

    @Test
    void aSourceThatThrowsAnErrorIsAlsoSwallowed() {
        Cancellation broken = () -> {
            throw new StackOverflowError("a disposed widget's listener chain");
        };

        assertFalse(Cancellation.guarded(broken).requested());
    }

    /**
     * The command line's press: the working thread's own interrupt flag.
     *
     * <p>Asserted in both directions on purpose. A source that always answers true would pass a test that only
     * checks the interrupted case, and would abandon every sync in every CLI that ever ran.
     */
    @Test
    void onInterruptReadsTheWorkingThreadsFlagAndDoesNotConsumeIt() {
        Cancellation stop = Cancellation.onInterrupt();
        assertFalse(stop.requested(), "an uninterrupted thread has not asked for anything");

        Thread.currentThread().interrupt();
        try {
            assertTrue(stop.requested());
            assertThrows(OperationAbandoned.class,
                    () -> stop.stopIfRequested(SafePoint.BETWEEN_RETRY_ATTEMPTS));
            assertTrue(Thread.currentThread().isInterrupted(),
                    "asking about the interrupt must not consume it: whoever set it may have meant shutdown, "
                            + "and the next blocking call has to still hear about it");
        } finally {
            Thread.interrupted(); // cleared here so this test cannot leak a stop into the next one
        }
    }

    @Test
    void guardingIsIdempotentAndCostsNothingForTheNullObject() {
        assertSame(Cancellation.NONE, Cancellation.guarded(null), "a null source is the null object");
        assertSame(Cancellation.NONE, Cancellation.guarded(Cancellation.NONE), "NONE cannot fail, so it is not wrapped");

        Cancellation once = Cancellation.guarded(() -> true);
        assertSame(once, Cancellation.guarded(once), "guarding a guarded source does not stack a second wrapper");
    }
}
