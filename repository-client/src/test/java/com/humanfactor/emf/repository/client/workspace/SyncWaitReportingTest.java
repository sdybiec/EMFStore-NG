package com.humanfactor.emf.repository.client.workspace;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reporting the wait, rather than only the give-up.
 *
 * <p>Everything these assertions read was already being computed and discarded: the attempt number and elapsed
 * time on the budget, the holder and remaining lease on the refusal. The client that waited thirty seconds and
 * then succeeded said nothing; the one that waited thirty seconds and failed explained itself once, at the end,
 * inside an exception.
 */
class SyncWaitReportingTest {

    private static SyncRetry threeQuickAttempts() {
        return SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(10), Duration.ofMillis(40))
                .withSleeper(delay -> { });
    }

    @Test void aWaitIsReportedBeforeItIsTaken() {
        // The ordering is the point. A report delivered after the sleep describes something the reader can no
        // longer be waiting for, which is the failure this seam exists to remove — in smaller form.
        List<String> order = new ArrayList<>();
        SyncRetry retry = SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(10), Duration.ofMillis(40))
                .withSleeper(delay -> order.add("slept"))
                .reportingWaitsTo(wait -> order.add("reported"));

        SyncRetry.Budget budget = retry.begin();
        budget.attempted();
        assertTrue(budget.pause(SyncWait.Cause.headMoved("push", "mine")));

        assertEquals(List.of("reported", "slept"), order);
    }

    @Test void theReportedDelayIsTheOneActuallySlept() {
        List<Duration> slept = new ArrayList<>();
        List<SyncWait> reported = new ArrayList<>();
        SyncRetry retry = SyncRetry.defaults()
                .withBackoff(Duration.ofMillis(25), Duration.ofMillis(200))
                .withSleeper(slept::add)
                .reportingWaitsTo(reported::add);

        SyncRetry.Budget budget = retry.begin();
        for (int i = 0; i < 4; i++) {
            budget.attempted();
            budget.pause(SyncWait.Cause.headMoved("push", "mine"));
        }

        assertEquals(4, reported.size());
        assertEquals(slept, reported.stream().map(SyncWait::retryingIn).toList(),
                "the figure shown is the jittered one that will elapse, not the nominal backoff");
        assertEquals(List.of(1, 2, 3, 4), reported.stream().map(SyncWait::attempt).toList());
    }

    @Test void aCapShortensTheReportedWaitAsWellAsTheRealOne() {
        // The lease cap is the case pauseAtMost exists for. A report that ignored it would tell the user to
        // expect a wait four times longer than the one about to happen.
        List<Duration> slept = new ArrayList<>();
        List<SyncWait> reported = new ArrayList<>();
        SyncRetry retry = SyncRetry.defaults()
                .withBackoff(Duration.ofSeconds(10), Duration.ofSeconds(30))
                .withSleeper(slept::add)
                .reportingWaitsTo(reported::add);

        SyncRetry.Budget budget = retry.begin();
        budget.attempted();
        budget.pauseAtMost(Duration.ofMillis(50), SyncWait.Cause.lockHeld("sync", "mine", "bob", null));

        assertEquals(1, reported.size());
        assertTrue(reported.get(0).retryingIn().toMillis() <= 50,
                "the reported wait respects the cap, was " + reported.get(0).retryingIn());
        assertEquals(slept.get(0), reported.get(0).retryingIn());
    }

    @Test void theReasonSurvivesToTheReport() {
        List<SyncWait> reported = new ArrayList<>();
        SyncRetry retry = threeQuickAttempts().reportingWaitsTo(reported::add);

        SyncRetry.Budget budget = retry.begin();
        budget.attempted();
        budget.pause(SyncWait.Cause.lockHeld("sync", "mine", "bob", Duration.ofSeconds(28)));
        budget.attempted();
        budget.pause(SyncWait.Cause.headMoved("push", "mine"));

        assertEquals(SyncWait.Reason.LOCK_HELD, reported.get(0).reason());
        assertTrue(reported.get(0).describe().contains("waiting for bob, whose lease has 28s left"),
                reported.get(0).describe());
        assertEquals(SyncWait.Reason.HEAD_MOVED, reported.get(1).reason());
        assertTrue(reported.get(1).describe().contains("the project moved on"), reported.get(1).describe());
    }

    /**
     * A held lock and a moved head are different events and the user's options differ, so they must not collapse
     * into one "retrying" message. The code already distinguishes them because it must — only a wait helps the
     * first, and only an update helps the second — and this keeps that distinction visible to the person waiting.
     */
    @Test void theTwoReasonsDoNotReadAlike() {
        SyncWait lock = SyncWait.Cause.lockHeld("sync", "mine", "bob", Duration.ofSeconds(28))
                .at(3, Duration.ofSeconds(9), Duration.ofSeconds(4));
        SyncWait head = SyncWait.Cause.headMoved("push", "mine")
                .at(3, Duration.ofSeconds(9), Duration.ofSeconds(4));

        assertFalse(lock.describe().equals(head.describe()));
        assertTrue(lock.describe().contains("attempt 3") && lock.describe().contains("retrying in 4s"),
                lock.describe());
    }

    @Test void anUnknownHolderIsNamedAsUnknownRatherThanGuessedAt() {
        assertEquals("another client", SyncWait.describeHolder(null, null));
        assertEquals("another client", SyncWait.describeHolder("  ", null));
        assertEquals("bob", SyncWait.describeHolder("bob", null));
    }

    /**
     * The reporter must survive the other {@code with…} copies.
     *
     * <p>{@link SyncRetry} is immutable-with-copies, so every builder method returns a new instance — and one that
     * dropped the reporter would silence the reports depending on the <em>order</em> the caller configured in.
     * That is a defect with no symptom at the call site: the code reads correctly and reports nothing.
     */
    @Test void configuringTheRestOfThePolicyDoesNotSilenceTheReports() {
        List<SyncWait> reported = new ArrayList<>();
        SyncRetry retry = SyncRetry.defaults()
                .reportingWaitsTo(reported::add)
                .withBackoff(Duration.ofMillis(10), Duration.ofMillis(20))
                .withDeadline(Duration.ofSeconds(5))
                .withSleeper(delay -> { });

        SyncRetry.Budget budget = retry.begin();
        budget.attempted();
        budget.pause(SyncWait.Cause.headMoved("push", "mine"));

        assertEquals(1, reported.size(), "a reporter configured before the rest of the policy still reports");
    }

    @Test void aListenerThatThrowsCannotFailTheOperationItDescribes() {
        RuntimeException hostile = new IllegalStateException("the progress bar exploded");
        SyncRetry retry = threeQuickAttempts().reportingWaitsTo(wait -> {
            throw hostile;
        });

        SyncRetry.Budget budget = retry.begin();
        budget.attempted();
        assertTrue(budget.pause(SyncWait.Cause.headMoved("push", "mine")),
                "the wait completed despite the listener — a diagnostic must not break its subject");
    }

    /**
     * Un-registering is as important as registering: a workbench closes its progress dialog and must be able to
     * stop being called into. Passing {@code null} restores the null object rather than installing one.
     */
    @Test void passingNoListenerSilencesAPolicyThatHadOne() {
        List<SyncWait> reported = new ArrayList<>();
        SyncRetry watched = threeQuickAttempts().reportingWaitsTo(reported::add);
        SyncRetry silenced = watched.reportingWaitsTo(null);

        SyncRetry.Budget watching = watched.begin();
        watching.attempted();
        watching.pause(SyncWait.Cause.headMoved("push", "mine"));

        SyncRetry.Budget quiet = silenced.begin();
        quiet.attempted();
        assertTrue(quiet.pause(SyncWait.Cause.headMoved("push", "mine")), "the wait still happens");

        assertEquals(1, reported.size(), "only the watched policy reported — silencing is not a copy of watching");
    }
}
