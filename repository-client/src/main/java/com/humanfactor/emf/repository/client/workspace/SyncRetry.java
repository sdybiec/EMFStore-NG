package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.progress.Cancellation;
import com.humanfactor.emf.repository.client.progress.SafePoint;

import java.time.Duration;
import java.util.function.Consumer;
import java.util.concurrent.ThreadLocalRandom;

/**
 * How a client waits before asking again after the server refuses a commit or a lock.
 *
 * <h2>Why this is in the SDK rather than in every adopter's code</h2>
 * Both synchronization paths refuse work under contention, and neither refusal is a failure — each is the server
 * saying *not now*. Handling that is a loop with three decisions in it (how long to wait, how long to keep
 * trying, what to report when the budget runs out), every adopter has to make all three, and the benchmark suite
 * measured what happens when they are made badly:
 *
 * <ul>
 *   <li><b>No wait at all.</b> A retry loop with no delay is not a retry loop, it is a spin. With 100 clients on
 *       one project it produced <b>98 of 100 clients landing nothing</b>: each client's retry was invalidated by
 *       whichever peer won the race, and every client re-asked instantly. With the backoff below, every client
 *       landed every edit. This is not a tuning difference; it is the difference between converging and not.</li>
 *   <li><b>A budget counted in attempts.</b> An attempt cap is calibrated against how long an attempt takes,
 *       which is a property of the datastore rather than of the client. A flat 50-attempt budget that was ample
 *       against an in-memory store silently lost commits against a durable one, where a single commit under
 *       contention costs tens of milliseconds. A real client retries until it succeeds or its user stops caring,
 *       and that is a <b>duration</b>.</li>
 *   <li><b>Retries that convoy.</b> Without jitter, clients refused at the same moment wake at the same moment
 *       and collide again. The randomization below spreads them.</li>
 * </ul>
 *
 * <p>Both findings are recorded, with the measurements, in
 * <a href="../../../../../../../../../../docs/design/benchmark-harness-failure-shapes.md">benchmark-harness-failure-shapes.md</a>
 * §1 and §3 — they were found as defects in the benchmark harness before being recognized as defects any adopter
 * would reproduce.
 *
 * <h2>What this deliberately does not do</h2>
 * It does not decide whether retrying is <em>safe</em>. That is the caller's question and depends on the verb: a
 * refused optimistic commit must re-read head and re-merge before its next attempt, which
 * {@link WorkspaceProject#push} does between calls to {@link #pause}. This type owns the waiting only.
 */
public final class SyncRetry {

    /** Waits out a delay. Injectable so a test can prove the backoff schedule without spending it. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration delay) throws InterruptedException;
    }

    /**
     * Reads elapsed time. Injectable for the same reason {@link Sleeper} is, and necessarily <em>together</em>
     * with it: a substituted sleeper returns at once while the real clock keeps running, so the two disagree and
     * a deadline-bounded budget cannot be asserted at all. A test that substitutes only the sleeper has to fall
     * back on the real one to keep them consistent, and is then at the mercy of the host's timer granularity —
     * which is how {@code theDefaultBudgetIsSpentInTimeRatherThanAttempts} came to fail on Windows, where a 1 ms
     * sleep costs a ~15.6 ms tick and a 60 ms window admitted one attempt instead of dozens.
     */
    @FunctionalInterface
    public interface Ticker {
        long nanoTime();
    }

    private static final Ticker SYSTEM_TICKER = System::nanoTime;

    private static final Duration DEFAULT_DEADLINE = Duration.ofSeconds(30);
    private static final Duration DEFAULT_MIN_BACKOFF = Duration.ofMillis(5);
    private static final Duration DEFAULT_MAX_BACKOFF = Duration.ofMillis(500);

    private final Duration deadline;
    private final Duration minBackoff;
    private final Duration maxBackoff;
    private final int maxAttempts;      // 0 = bounded only by the deadline
    private final Sleeper sleeper;
    private final Ticker ticker;

    /**
     * Told about each wait before it is taken. {@link #SILENT} until a caller asks, because a client nobody is
     * watching should not pay to describe itself.
     */
    private Consumer<SyncWait> reporter = SILENT;

    /** The null object: a budget with nowhere to report keeps every call site unconditional. */
    public static final Consumer<SyncWait> SILENT = wait -> { };

    /**
     * Asked, between attempts, whether the user wants to stop waiting. {@link Cancellation#NONE} until a caller
     * binds one — see {@link SafePoint#BETWEEN_RETRY_ATTEMPTS} for why this is the safe point and not the loop.
     */
    private Cancellation stopSignal = Cancellation.NONE;

    private SyncRetry(Duration deadline, Duration minBackoff, Duration maxBackoff, int maxAttempts,
                      Sleeper sleeper, Ticker ticker) {
        this.deadline = deadline;
        this.minBackoff = minBackoff;
        this.maxBackoff = maxBackoff;
        this.maxAttempts = maxAttempts;
        this.sleeper = sleeper;
        this.ticker = ticker;
    }

    /**
     * Keep trying for 30 seconds, backing off from 5&nbsp;ms to 500&nbsp;ms with jitter.
     *
     * <p>The deadline is what a user will plausibly wait for a save, not a measured constant — it is the one
     * value here that is a product decision rather than a finding. The backoff bounds are shaped by the
     * measurements: a first retry fast enough to win an uncontended race, a ceiling low enough that a client
     * which has waited its turn does not then sit idle while the project is free.
     */
    public static SyncRetry defaults() {
        return new SyncRetry(DEFAULT_DEADLINE, DEFAULT_MIN_BACKOFF, DEFAULT_MAX_BACKOFF, 0,
                SyncRetry::sleepMillis, SYSTEM_TICKER);
    }

    /**
     * A fixed number of immediate retries with no delay — the shape {@code push} had before this type existed.
     *
     * <p>Offered so the previous behaviour stays reachable for a caller that depends on it, and named so that
     * choosing it is deliberate. It is the shape measured above at 98 clients in 100 landing nothing under
     * contention; prefer {@link #defaults()} unless you know your project has one writer.
     */
    public static SyncRetry immediateAttempts(int attempts) {
        return new SyncRetry(Duration.ofDays(1), Duration.ZERO, Duration.ZERO, attempts,
                SyncRetry::sleepMillis, SYSTEM_TICKER);
    }

    /** How long to keep retrying before giving up. */
    public SyncRetry withDeadline(Duration newDeadline) {
        return carrying(new SyncRetry(newDeadline, minBackoff, maxBackoff, maxAttempts, sleeper, ticker));
    }

    /** The backoff bounds; the delay doubles from {@code min}, capped at {@code max}, jittered on each wait. */
    public SyncRetry withBackoff(Duration min, Duration max) {
        return carrying(new SyncRetry(deadline, min, max, maxAttempts, sleeper, ticker));
    }

    /**
     * Substitutes the clock, so a test can assert a <em>deadline</em> rather than endure it.
     *
     * <p>Pair it with {@link #withSleeper}: a fake sleeper that advances this ticker by the delay it was asked
     * to wait keeps the two consistent, which is what makes a time-bounded budget assertable without the test
     * depending on the host's timer granularity.
     */
    public SyncRetry withTicker(Ticker newTicker) {
        return carrying(new SyncRetry(deadline, minBackoff, maxBackoff, maxAttempts, sleeper, newTicker));
    }

    /** Substitutes the wait, so a test can assert the schedule rather than endure it. */
    public SyncRetry withSleeper(Sleeper newSleeper) {
        return carrying(new SyncRetry(deadline, minBackoff, maxBackoff, maxAttempts, newSleeper, ticker));
    }

    /**
     * A copy of this policy that reports each wait to {@code listener} before taking it.
     *
     * <p>On the policy rather than on the budget because the policy is what a caller already passes in — a CLI
     * hands one down from its command, the workbench would hand one down from its progress dialog — and a
     * per-operation registration would have to be threaded through every façade method that takes a
     * {@link SyncRetry} today.
     *
     * <p>The listener runs on the waiting thread, immediately before the sleep. A listener that throws would fail
     * the operation it is describing, so a throw is swallowed after it is given its chance — the rule every
     * listener in this client follows, for the reason a diagnostic that destroys its subject is worse than none.
     */
    public SyncRetry reportingWaitsTo(Consumer<SyncWait> listener) {
        SyncRetry copy = carrying(new SyncRetry(deadline, minBackoff, maxBackoff, maxAttempts, sleeper, ticker));
        copy.reporter = listener == null ? SILENT : listener;
        return copy;
    }

    /**
     * A copy of this policy that stops between attempts when {@code stop} has been requested.
     *
     * <p>Attached to the policy for the same reason the reporter is: the policy is what a caller already hands
     * down, and the waiting is the only part of a retry loop this type owns. A user who stops a contended sync
     * is stopping the <em>wait</em>, which is where all the time went.
     *
     * <p>{@linkplain Cancellation#guarded Guarded} here, where it is accepted, so a source that throws leaves the
     * loop retrying rather than abandoning work nobody asked to abandon.
     */
    public SyncRetry stoppableBy(Cancellation stop) {
        SyncRetry copy = carrying(new SyncRetry(deadline, minBackoff, maxBackoff, maxAttempts, sleeper, ticker));
        copy.stopSignal = stop == null ? Cancellation.NONE : Cancellation.guarded(stop);
        return copy;
    }

    /**
     * Carries the reporter and the stop signal across the other {@code with…} copies.
     *
     * <p>So that configuring order cannot silence either one — a {@code withDeadline} after a
     * {@code reportingWaitsTo} used to return a policy that had quietly stopped reporting.
     */
    private SyncRetry carrying(SyncRetry copy) {
        copy.reporter = this.reporter;
        copy.stopSignal = this.stopSignal;
        return copy;
    }

    /** The real wait. Spelled out rather than {@code Thread::sleep}, whose Duration overload is not on every target. */
    private static void sleepMillis(Duration delay) throws InterruptedException {
        Thread.sleep(Math.max(0, delay.toMillis()));
    }

    /** A fresh attempt counter and clock for one logical operation. */
    public Budget begin() {
        return new Budget();
    }

    /**
     * One operation's remaining time and attempts.
     *
     * <p>Stateful and single-use by design: the backoff has to grow across the attempts of <em>one</em> push,
     * and start again for the next one. A shared, reset-able counter is how a second caller inherits the first
     * caller's exhausted budget.
     */
    public final class Budget {

        private final long startedAt = ticker.nanoTime();
        private long nextBackoffMillis = Math.max(0, minBackoff.toMillis());
        private int attempts;

        /** Whether another attempt is allowed. Checked before attempting, not after failing. */
        public boolean mayAttempt() {
            if (maxAttempts > 0 && attempts >= maxAttempts) {
                return false;
            }
            return elapsed().compareTo(deadline) < 0;
        }

        /** Records that an attempt is being made. */
        public void attempted() {
            attempts++;
        }

        /**
         * Waits before the next attempt, growing the delay and spreading it with jitter.
         *
         * @return false if the wait was interrupted, in which case the caller should stop and let the interrupt
         *         stand rather than treating it as a refusal to retry
         */
        public boolean pause() {
            return pauseAtMost(null, null);
        }

        /** {@link #pause()}, saying why — so a caller watching can be told what is being waited for. */
        public boolean pause(SyncWait.Cause cause) {
            return pauseAtMost(null, cause);
        }

        /**
         * {@link #pause()}, but never sleeping longer than {@code cap}.
         *
         * <p>For a caller that has learned something about when waiting stops being useful — the sync lock's
         * remaining lease is the case this exists for, since sleeping past the expiry means arriving late to the
         * one moment the lock is certainly free. The cap only ever <em>shortens</em> a wait: it is deliberately
         * not a floor, because the event that normally ends the wait (the holder releasing) happens long before
         * any such deadline, and a caller that slept to the deadline would miss it by three orders of magnitude.
         *
         * <p>The backoff still grows on a capped pause. The cap is a fact about the world, not about how hard
         * this caller has been trying, so letting it reset the schedule would make a contended client more
         * aggressive precisely when it has learned it is blocked.
         *
         * @param cap the longest this pause may sleep, or {@code null} for no cap
         */
        public boolean pauseAtMost(Duration cap) {
            return pauseAtMost(cap, null);
        }

        /** {@link #pauseAtMost(Duration)}, saying why. */
        public boolean pauseAtMost(Duration cap, SyncWait.Cause cause) {
            // The declared safe point, checked before the wait and again after it. Before, because a stop asked
            // for during the last attempt should not buy another one; after, because the wait is the thing the
            // user is stopping and noticing only at the *next* pause would spend a whole further attempt first.
            // Both moments are between attempts, which is the only place either loop can be left without a torn
            // state — see SafePoint.BETWEEN_RETRY_ATTEMPTS.
            stopSignal.stopIfRequested(SafePoint.BETWEEN_RETRY_ATTEMPTS);
            if (nextBackoffMillis <= 0) {
                return true; // the immediate-attempts shape: no wait, and none to grow
            }
            long jittered = nextBackoffMillis + ThreadLocalRandom.current().nextLong(nextBackoffMillis + 1);
            if (cap != null) {
                jittered = Math.min(jittered, Math.max(0, cap.toMillis()));
            }
            // Reported before the sleep, not after: a report that arrives when the wait is over describes
            // something the reader can no longer be waiting for, which is the defect this whole seam is about.
            // The jittered, capped figure is the one reported, because it is the one that will actually elapse.
            report(cause, Duration.ofMillis(jittered));
            try {
                sleeper.sleep(Duration.ofMillis(jittered));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                // Restored first, then the stop signal is asked — because for a frontend with no cancel widget
                // the interrupt IS the press (Cancellation.onInterrupt), and it arrives here rather than at
                // either check above: it lands while this thread is inside the sleep. Without this the wait a
                // user stopped would return false, and every caller answers false by breaking out into
                // recordRetriesExhausted and SyncNotConvergedException — the misreport SafePoint.
                // BETWEEN_RETRY_ATTEMPTS exists to avoid, reached by the one route that bypassed it.
                //
                // Asked rather than assumed: an interrupt is not always a user stop. With no signal bound
                // (Cancellation.NONE, the default) this is exactly the old behaviour, so a shutdown that
                // interrupts an SDK worker still gets its quiet false.
                stopSignal.stopIfRequested(SafePoint.BETWEEN_RETRY_ATTEMPTS);
                return false;
            }
            nextBackoffMillis = Math.min(Math.max(1, maxBackoff.toMillis()), nextBackoffMillis * 2);
            stopSignal.stopIfRequested(SafePoint.BETWEEN_RETRY_ATTEMPTS);
            return true;
        }

        private void report(SyncWait.Cause cause, Duration sleepingFor) {
            if (cause == null || reporter == SILENT) {
                return;
            }
            try {
                reporter.accept(cause.at(attempts, elapsed(), sleepingFor));
            } catch (RuntimeException listenerFailed) {
                // Swallowed: the caller is mid-retry on the user's work, and a progress listener must not be able
                // to turn a recoverable wait into a failed sync.
            }
        }

        /** Attempts made so far — carried into the give-up report so the reader knows what was tried. */
        public int attempts() {
            return attempts;
        }

        /** Wall-clock time this operation has been trying for. */
        public Duration elapsed() {
            return Duration.ofNanos(ticker.nanoTime() - startedAt);
        }
    }
}
