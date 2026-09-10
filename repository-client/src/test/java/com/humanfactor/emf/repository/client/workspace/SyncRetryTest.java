package com.humanfactor.emf.repository.client.workspace;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The waiting policy behind {@code push} and {@code syncWhenFree}.
 *
 * <p>Every test here substitutes the sleeper, so the schedule is asserted rather than endured — a test that
 * really waits half a second per attempt teaches its author to shorten the delays under test until they no
 * longer resemble the ones that ship.
 */
class SyncRetryTest {

    /** A sleeper that records what it was asked to wait and returns at once. */
    private static final class Recording implements SyncRetry.Sleeper {
        private final List<Long> waits = new ArrayList<>();

        @Override public void sleep(Duration delay) {
            waits.add(delay.toMillis());
        }
    }

    /**
     * The delay grows and is capped.
     *
     * <p>Asserted as bounds rather than exact values because each wait is jittered — the randomization is what
     * stops clients refused at the same instant waking at the same instant, so a test demanding exact delays
     * would be demanding the defect.
     */
    @Test
    void theDelayGrowsFromTheFloorAndStopsAtTheCeiling() {
        Recording sleeper = new Recording();
        SyncRetry retry = SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(10), Duration.ofMillis(40))
                .withSleeper(sleeper);

        SyncRetry.Budget budget = retry.begin();
        for (int i = 0; i < 6; i++) {
            budget.pause();
        }

        assertEquals(6, sleeper.waits.size(), "every pause must actually wait");
        // Jitter is a full doubling, so a wait sits in [base, 2*base]: 10, 20, 40 then capped at 40.
        assertTrue(sleeper.waits.get(0) >= 10 && sleeper.waits.get(0) <= 20,
                "the first wait should be about the floor, was " + sleeper.waits.get(0));
        assertTrue(sleeper.waits.get(1) >= 20 && sleeper.waits.get(1) <= 40,
                "the second wait should have doubled, was " + sleeper.waits.get(1));
        for (long later : sleeper.waits.subList(3, sleeper.waits.size())) {
            assertTrue(later <= 80,
                    "waits must stop growing at the ceiling, or a client that has waited its turn sits idle "
                            + "while the project is free: " + later);
        }
        assertTrue(sleeper.waits.get(5) >= sleeper.waits.get(0),
                "the schedule must grow overall, or contending clients keep colliding at the same interval");
    }

    /** Jitter actually varies the wait — without it, clients refused together retry together, forever. */
    @Test
    void theWaitIsJitteredRatherThanFixed() {
        Recording sleeper = new Recording();
        SyncRetry retry = SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(50), Duration.ofMillis(50))
                .withSleeper(sleeper);
        for (int run = 0; run < 40; run++) {
            retry.begin().pause();
        }
        assertTrue(sleeper.waits.stream().distinct().count() > 1,
                "every wait was identical, so clients refused at the same moment will wake at the same moment "
                        + "and collide again — the convoy this jitter exists to break up");
    }

    /**
     * The budget is a duration, not an attempt count.
     *
     * <p>The distinction that cost the benchmark suite a silent ten-commit loss: an attempt cap is calibrated
     * against how long an attempt takes, which is a property of the datastore rather than of the client.
     */
    @Test
    void theDefaultBudgetIsSpentInTimeRatherThanAttempts() {
        SyncRetry retry = SyncRetry.defaults()
                .withDeadline(Duration.ofMillis(60))
                .withBackoff(Duration.ofMillis(1), Duration.ofMillis(1));
        SyncRetry.Budget budget = retry.begin();

        int attempts = 0;
        while (budget.mayAttempt()) {
            budget.attempted();
            budget.pause();
            attempts++;
        }
        assertTrue(attempts > 3,
                "a deadline-bounded budget should allow many attempts inside its window, not a fixed few: "
                        + attempts);
        assertTrue(budget.elapsed().toMillis() >= 60,
                "the budget ended before its deadline, so something other than the clock stopped it");
    }

    /** The old shape stays reachable, and is bounded by attempts with no waiting, exactly as before. */
    @Test
    void theImmediateAttemptShapeIsStillAvailableForCallersThatDependedOnIt() {
        Recording sleeper = new Recording();
        SyncRetry.Budget budget = SyncRetry.immediateAttempts(16).withSleeper(sleeper).begin();
        int attempts = 0;
        while (budget.mayAttempt()) {
            budget.attempted();
            budget.pause();
            attempts++;
        }
        assertEquals(16, attempts, "immediateAttempts(16) must allow exactly 16 attempts");
        assertEquals(List.of(), sleeper.waits, "the immediate shape must not wait — that is what makes it the "
                + "old behaviour rather than a slower version of the new one");
    }

    /**
     * A cap shortens a wait and never lengthens one.
     *
     * <h2>The mistake this exists to prevent</h2>
     * The cap was proposed as "sleep until the holder's lease frees the lock", which reads as sleeping <em>for</em>
     * the remaining lease. That would be catastrophic and the numbers say why: a sync lock is held for a measured
     * p95 of 1&nbsp;ms against a 30&nbsp;s lease, so the lease is about 30,000&times; the wait that actually ends
     * a refusal. Sleeping it out would turn a millisecond into thirty seconds on essentially every refusal.
     *
     * <p>So the contract is a ceiling in one direction only: {@code min(backoff, cap)}. A large cap must leave the
     * schedule untouched — that is the common case, where the holder is alive and about to release — and a small
     * one must clamp, so a retry lands at the expiry rather than past it.
     */
    @Test
    void aCapShortensAWaitAndNeverLengthensOne() {
        Recording generous = new Recording();
        SyncRetry.Budget roomy = SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(10), Duration.ofMillis(10))
                .withSleeper(generous).begin();
        roomy.pauseAtMost(Duration.ofSeconds(30));
        assertTrue(generous.waits.get(0) <= 20,
                "a cap far above the backoff must not extend the wait toward it — sleeping out a 30 s lease to "
                        + "wait for a 1 ms hold is the whole mistake this parameter must not make. Slept "
                        + generous.waits.get(0) + " ms");

        Recording tight = new Recording();
        SyncRetry.Budget clamped = SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(500), Duration.ofMillis(500))
                .withSleeper(tight).begin();
        clamped.pauseAtMost(Duration.ofMillis(40));
        assertTrue(tight.waits.get(0) <= 40,
                "a cap below the backoff must clamp it, or the retry lands after the moment it was waiting for: "
                        + tight.waits.get(0));
    }

    /**
     * The backoff still grows across a capped pause.
     *
     * <p>The cap is a fact about the world — when the holder's lease ends — not a statement about how hard this
     * caller has been trying. Letting it reset or hold back the schedule would make a client that has learned it
     * is blocked retry <em>more</em> aggressively than one that has not.
     */
    @Test
    void aCappedPauseStillAdvancesTheSchedule() {
        Recording sleeper = new Recording();
        SyncRetry.Budget budget = SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(10), Duration.ofMillis(1_000))
                .withSleeper(sleeper).begin();
        budget.pauseAtMost(Duration.ofMillis(1)); // clamped hard
        budget.pauseAtMost(Duration.ofMillis(1)); // clamped hard again
        budget.pause();                           // uncapped: must reflect two doublings, not the floor

        assertTrue(sleeper.waits.get(2) >= 40,
                "the schedule did not advance while pauses were being capped, so a blocked client would keep "
                        + "asking at its floor interval: " + sleeper.waits);
    }

    /** An interrupt stops the loop rather than being swallowed into another retry. */
    @Test
    void anInterruptedWaitStopsTheCallerAndKeepsTheFlag() {
        SyncRetry retry = SyncRetry.defaults().withSleeper(delay -> {
            throw new InterruptedException("shutting down");
        });
        SyncRetry.Budget budget = retry.begin();

        assertFalse(budget.pause(), "an interrupted wait must tell the caller to stop, not to try again");
        assertTrue(Thread.interrupted(),
                "the interrupt flag must be restored, or a shutdown is swallowed by a retry loop and the thread "
                        + "keeps working after being asked to stop");
    }
}
