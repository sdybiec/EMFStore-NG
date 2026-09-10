package com.humanfactor.emf.repository.client;

import java.time.Duration;

/**
 * A {@code sync} took longer than its lock lease, and another client took the project before it could commit.
 *
 * <h2>Why this can be stated as a fact rather than guessed at</h2>
 * The server refuses a commit with {@code CommitRejectedException.Reason#LOCKED} whenever
 * {@code locks.heldByOther} is true, and the client cannot tell from that reason alone whether it collided with a
 * peer or lost its own lease. <b>Inside {@code sync} it can.</b> Between acquiring the lock and releasing it, the
 * caller <em>is</em> the owner, and {@code heldByOther} compares against the owner: a live lease held by this
 * client makes it false. So a {@code LOCKED} refusal at that point has exactly one explanation — this client's
 * lease expired and someone else reclaimed the project.
 *
 * <p>That proof needs no clock comparison, which matters because the lease is an absolute server-side stamp and
 * the client's clock may disagree with it. The elapsed time reported below is measured locally with a monotonic
 * clock and is the duration of this client's own critical section, not a difference between two machines' wall
 * clocks.
 *
 * <h2>What it means for the caller</h2>
 * Nothing was corrupted and nothing was committed: the failure is safe, which is what makes it easy to miss. What
 * was lost is the <em>work</em> — the update, the merge, and the change package were all computed against a
 * project this client no longer owned. The pending edits are intact and the next {@code sync} will carry them.
 *
 * <p>Recurrence is a sizing problem, not a bug in the caller. Either the lease is shorter than this project's
 * honest sync time (raise {@code vellum.sync.lock-lease}) or the critical section is doing more than it should —
 * an interactive merge inside {@code sync} is the classic version, which is why the policy-taking overload refuses
 * an {@code InteractiveMergePolicy} outright. Watch {@code vellum_lock_stale_breaks_total} beside
 * {@code vellum_commit_locked_rejections_total}: the two rising together is this, at scale.
 */
public class SyncLeaseExpiredException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient String projectId;
    private final transient Duration heldFor;

    public SyncLeaseExpiredException(String projectId, Duration heldFor, Throwable cause) {
        super("sync of '" + projectId + "' ran for " + heldFor.toMillis() + " ms and outlived its lock lease: "
                + "another client reclaimed the project, so the commit was refused. Nothing was committed and the "
                + "local edits are intact — the next sync will carry them. If this recurs, the lease is shorter "
                + "than this project's sync (raise vellum.sync.lock-lease) or the critical section is too wide",
                cause);
        this.projectId = projectId;
        this.heldFor = heldFor;
    }

    /** The project whose lease was lost. */
    public String projectId() {
        return projectId;
    }

    /**
     * How long this client's critical section ran before the refusal — measured monotonically on this machine.
     *
     * <p>The number to compare against the configured lease when deciding whether to widen the lease or narrow
     * the section. It is a lower bound on the true overrun, since the lease had already expired by the time the
     * commit was refused.
     */
    public Duration heldFor() {
        return heldFor;
    }
}
