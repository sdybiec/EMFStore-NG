package com.humanfactor.emf.repository.client.workspace;

import java.time.Duration;

/**
 * A push or sync kept being refused until its retry budget ran out.
 *
 * <h2>Why this is not an {@code IllegalStateException} any more, and why it still is one</h2>
 * Running out of retries is a <b>liveness</b> outcome: the project was busy, the work is still pending locally,
 * and trying again later is a reasonable thing to do. Reporting it as a bare {@code IllegalStateException} — as
 * {@code push} did — gave the caller no way to tell it apart from a programming error, so the only handling
 * available was to catch a type that also means "you called this wrong" and hope. The benchmark harness hit the
 * same wall from the other side and had to add a separate give-up counter before an exhausted budget stopped
 * reading as success.
 *
 * <p>It extends {@code IllegalStateException} so that existing {@code catch} blocks and any code depending on the
 * previous behaviour keep working unchanged. That is a deliberate compromise: the type is new information for
 * callers who want it, and no change at all for callers who do not.
 *
 * <h2>What to do with one</h2>
 * The pending work is <em>not</em> lost — it is still in the local project space, and the next push or sync will
 * carry it. Reasonable responses are to surface it to the user as "the project is busy, still saving locally", to
 * retry later with a longer {@link SyncRetry#withDeadline deadline}, or, if it happens routinely rather than under
 * a burst, to read it as the signal that this project has more concurrent writers than its server can serialize —
 * see <a href="../../../../../../../../../../docs/design/deployment-sizing-and-tuning.md">deployment-sizing-and-tuning.md</a>.
 *
 * <p>What it does <b>not</b> mean is that anything was committed twice or lost. Both paths refuse before doing
 * work, and a refused commit leaves the local batch and its commit token intact.
 */
public class SyncNotConvergedException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    private final transient String projectName;
    private final transient int attempts;
    private final transient Duration elapsed;

    public SyncNotConvergedException(String verb, String projectName, int attempts, Duration elapsed) {
        this(verb, projectName, attempts, elapsed, null);
    }

    /**
     * With {@code detail} naming what the last refusal said — who held the lock and how long its lease had left.
     *
     * <p>Worth carrying because it separates the two ways this exception happens, which look identical without it:
     * losing repeatedly to <em>busy peers</em>, and being blocked by <em>one holder that died</em> and whose lease
     * is running out the clock. The first is contention and a longer deadline helps; the second is a stuck project
     * and a longer deadline just waits longer for the same expiry.
     */
    public SyncNotConvergedException(String verb, String projectName, int attempts, Duration elapsed,
            String detail) {
        super(verb + " of '" + projectName + "' did not converge: " + attempts + " attempt(s) over "
                + elapsed.toMillis() + " ms were each refused because the project was busy"
                + (detail == null ? "" : " (" + detail + ")") + ". The work is still "
                + "pending locally and the next " + verb + " will carry it; retry later, or give the operation a "
                + "longer deadline via SyncRetry.withDeadline");
        this.projectName = projectName;
        this.attempts = attempts;
        this.elapsed = elapsed;
    }

    /** The project whose pushes or syncs were refused. */
    public String projectName() {
        return projectName;
    }

    /** How many attempts were made — with {@link #elapsed}, enough to tell a burst from a saturated server. */
    public int attempts() {
        return attempts;
    }

    /** How long the caller spent trying. */
    public Duration elapsed() {
        return elapsed;
    }
}
