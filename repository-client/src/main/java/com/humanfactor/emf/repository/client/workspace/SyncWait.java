package com.humanfactor.emf.repository.client.workspace;

import java.time.Duration;
import java.util.Objects;

/**
 * One wait a retry budget is about to take, reported <em>while</em> it waits.
 *
 * <h2>Why this exists</h2>
 * Everything in it was already computed and thrown away. {@code SyncRetry.Budget} knows the attempt number, the
 * elapsed time and the delay it is about to sleep; {@code LockUnavailableException} carries the holder and their
 * remaining lease; and {@code WorkspaceSdk} already composes the last two into a sentence — which it uses in
 * exactly one place, the {@code SyncNotConvergedException} thrown when the budget is spent.
 *
 * <p>So a client that waited thirty seconds and then succeeded said nothing at all, and one that waited thirty
 * seconds and gave up explained itself once, at the end, in an exception. <b>A diagnostic that exists and is only
 * shown on failure is not a diagnostic, it is an epitaph.</b> This is the same information, delivered while it is
 * still actionable.
 *
 * <h2>The reason is not decoration</h2>
 * The three retry loops in this client wait for two different things, and they already tell them apart because
 * they must: a commit refused by a <em>held lock</em> is not stale and updating would be a wasted round trip,
 * while a commit refused by a <em>moved head</em> needs an update before it can be retried at all. A user watching
 * a spinner wants that distinction more than the numbers — "another person is editing" and "the project moved
 * under you" call for different patience.
 *
 * @param operation    the verb the caller is running: {@code push}, {@code sync}, {@code drain}
 * @param localName    the workspace-local name of the project being waited on
 * @param reason       why this wait is happening
 * @param holder       who holds the lock, when known and when {@code reason} is {@link Reason#LOCK_HELD}
 * @param holderLease  the holder's remaining lease, when the refusal carried one
 * @param attempt      attempts made so far, including the one that just failed
 * @param elapsed      how long this operation has been trying
 * @param retryingIn   how long this wait will last — the jittered, capped backoff, not the nominal one
 */
public record SyncWait(String operation, String localName, Reason reason, String holder, Duration holderLease,
                       int attempt, Duration elapsed, Duration retryingIn) {

    /** What is being waited for. */
    public enum Reason {
        /** Another client holds the project's sync lock; only waiting helps. */
        LOCK_HELD,
        /** The branch head moved, so the attempt must be rebased onto it and retried. */
        HEAD_MOVED
    }

    /**
     * The caller-known half of a wait: everything a retry budget cannot work out for itself.
     *
     * <p>Split from the record rather than passed as five arguments because the budget fills in the other three,
     * and a method taking eight positional values is one nobody can call correctly.
     */
    public record Cause(String operation, String localName, Reason reason, String holder, Duration holderLease) {

        public Cause {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(reason, "reason");
        }

        /** A wait on a held lock whose holder and lease may or may not have been reported by the server. */
        public static Cause lockHeld(String operation, String localName, String holder, Duration holderLease) {
            return new Cause(operation, localName, Reason.LOCK_HELD, holder, holderLease);
        }

        /** A wait for a head that moved under this client. */
        public static Cause headMoved(String operation, String localName) {
            return new Cause(operation, localName, Reason.HEAD_MOVED, null, null);
        }

        SyncWait at(int attempt, Duration elapsed, Duration retryingIn) {
            return new SyncWait(operation, localName, reason, holder, holderLease, attempt, elapsed, retryingIn);
        }

        /**
         * How to name this cause in a <b>give-up</b> report — {@link SyncNotConvergedException}'s {@code detail}.
         *
         * <h2>Why this is not {@link SyncWait#describe()}</h2>
         * That one is for somebody who is still waiting and says what is happening now ("rebasing", "retrying in
         * 2s"). This one is for somebody reading why a budget ran out, where the tense is past and the retry
         * advice has already failed. Same two reasons, two audiences.
         *
         * <p>It lives here rather than at the throw site for the reason {@link SyncWait#describeHolder} already
         * records: two sentences describing the same refusal, in two files, are two sentences that will disagree
         * — and the one a user reads most is the one updated least, because it only appears once something has
         * gone wrong. {@code WorkspaceSdk}'s locked path reached that conclusion first; the optimistic loop was
         * building these causes and throwing them away.
         */
        public String giveUpDetail() {
            return reason == Reason.LOCK_HELD
                    ? "the lock was held by " + describeHolder(holder, holderLease)
                    : "the head kept moving";
        }
    }

    /**
     * Who is holding this up, phrased once.
     *
     * <p>Shared with the give-up report rather than written twice. Two sentences describing the same refusal, in
     * two files, are two sentences that will disagree — and the one a user reads most is the one that gets
     * updated least, because it only appears when something has already gone wrong.
     */
    public static String describeHolder(String holder, Duration holderLease) {
        String who = holder == null || holder.isBlank() ? "another client" : holder;
        return holderLease == null
                ? who
                : who + ", whose lease has " + seconds(holderLease) + " left";
    }

    /** A line to show a user who is waiting and wants to know why. */
    public String describe() {
        String why = reason == Reason.LOCK_HELD
                ? "waiting for " + describeHolder(holder, holderLease)
                : "the project moved on — rebasing";
        return why + " (attempt " + attempt + ", retrying in " + seconds(retryingIn) + ")";
    }

    private static String seconds(Duration duration) {
        long millis = Math.max(0, duration.toMillis());
        return millis < 1000 ? millis + " ms" : (millis / 1000) + "s";
    }
}
