package com.humanfactor.emf.repository.api;

/**
 * Thrown when a {@code sync} lock is held by another client (spec §7.3).
 *
 * <h2>What a refusal now tells you, and what it deliberately does not</h2>
 * Acquisition never blocks — a contender is refused at once — so the client owns the waiting, and until this
 * carried {@link #remainingLeaseMillis()} it had nothing to wait on but a blind backoff. The server already knew
 * how long the holder's lease had left ({@code LockManager} reads the holder's token to name it) and threw that
 * away, keeping only the owner's name in a message.
 *
 * <h2>Why this is a ceiling and not a sleep duration</h2>
 * <b>Do not sleep for the remaining lease.</b> It is the moment the lock becomes breakable if the holder is
 * <em>dead</em>, and that is not how locks normally free — they free when the holder releases. Measured across 100
 * clients on one project, a lock is <b>held for a p95 of 1&nbsp;ms against a 30&nbsp;s lease</b>, a ratio of about
 * 30,000:1. Waiting out the lease would therefore turn a millisecond wait into thirty seconds on essentially every
 * refusal.
 *
 * <p>What it is good for is bounding and deciding:
 *
 * <ul>
 *   <li><b>Capping</b> a backoff so a retry never overshoots the expiry — {@code min(backoff, remaining)}, which is
 *       what {@code WorkspaceSdk.syncWhenFree} does.</li>
 *   <li><b>Reporting</b>: "held by bob, up to 28 s left" is a diagnosable answer to "why is my save slow"; "locked
 *       by bob" is not.</li>
 *   <li><b>Policy</b>: an interactive caller can offer to wait or cancel, which it cannot do without knowing the
 *       worst case.</li>
 * </ul>
 *
 * <p>It is a <em>duration</em> and not an absolute expiry on purpose: an absolute stamp crossing a wire would
 * require the client's clock to agree with the server's, and a skewed client would then compute a negative or
 * wildly long wait from a correct answer.
 */
public final class LockUnavailableException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** What {@link #remainingLeaseMillis()} returns when the refusal did not carry one. */
    public static final long UNKNOWN_LEASE = -1;

    private final String holder;
    private final long remainingLeaseMillis;

    public LockUnavailableException(String projectId, String holder) {
        this(projectId, holder, UNKNOWN_LEASE);
    }

    public LockUnavailableException(String projectId, String holder, long remainingLeaseMillis) {
        super("project " + projectId + " is locked by " + holder
                + (remainingLeaseMillis >= 0 ? " (lease expires in " + remainingLeaseMillis + " ms)" : ""));
        this.holder = holder;
        this.remainingLeaseMillis = remainingLeaseMillis;
    }

    /** Reconstructs the exception from a transport error message (spec §3.2). */
    public LockUnavailableException(String message) {
        this(message, UNKNOWN_LEASE);
    }

    /** Reconstructs from a transport that carried the remaining lease alongside the message. */
    public LockUnavailableException(String message, long remainingLeaseMillis) {
        super(message);
        this.holder = null;
        this.remainingLeaseMillis = remainingLeaseMillis;
    }

    /** Who holds it, when the refusal was raised in process; {@code null} once it has crossed a wire. */
    public String holder() {
        return holder;
    }

    /**
     * How long the holder's lease still has to run, or {@link #UNKNOWN_LEASE} when the refusal did not carry it
     * (an older server, or a transport that does not forward it).
     *
     * <p>An upper bound on the wait, not an estimate of it — see the class note before using it as a delay.
     */
    public long remainingLeaseMillis() {
        return remainingLeaseMillis;
    }

    /** Whether a remaining lease is known, so a caller can branch without comparing against the sentinel. */
    public boolean hasRemainingLease() {
        return remainingLeaseMillis >= 0;
    }
}
