package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * A cumulative, subject-keyed commit budget (spec §13.2, §14.7): a lifetime cap on how much a
 * given <em>subject</em> may write — total commits and/or total operations — enforced in the
 * secured commit path. The subject is an opaque key: an authenticated identity for
 * {@link IdentityQuota}, or a tenant for the tenant-scoped quota. Unlike the short-window rate
 * limiter (flow control) and the per-project {@code QuotaPolicy}, this is a budget attributed to
 * <em>who</em> is writing.
 *
 * <p>Enforcement is a two-phase reservation so it is both race-safe and refunded on failure:
 * {@link #reserve} atomically checks the incoming commit against the budget and holds capacity for
 * it; the caller {@linkplain Reservation#confirm() confirms} the reservation once the commit lands,
 * or {@linkplain Reservation#cancel() cancels} it if the commit is rejected — so a failed commit
 * consumes no quota, and two concurrent commits for the same subject cannot both slip a bare
 * pre-check.
 */
public interface CommitQuota {

    /** Sentinel disabling a dimension (no cap). */
    long UNLIMITED = -1L;

    /**
     * Retunes the budget at runtime — an operator raising or lowering the cap live (through the admin surface)
     * without a restart. Applies to the next reservation; already confirmed usage is untouched, and a lowered
     * cap simply rejects new commits until usage falls back under it. {@link #UNLIMITED} (-1) disables a
     * dimension. Optional — the default rejects it, so a quota that cannot be retuned (e.g. a fixed window) is
     * explicit.
     */
    default void reconfigure(long maxCommits, long maxOperations) {
        throw new UnsupportedOperationException("this quota does not support runtime reconfigure");
    }

    /**
     * Atomically reserves capacity for a pending commit of {@code operations} operations by
     * {@code subject}, throwing a quota-exceeded exception if it would exceed the budget. The
     * returned handle must be {@linkplain Reservation#confirm() confirmed} or
     * {@linkplain Reservation#cancel() cancelled}.
     */
    Reservation reserve(String subject, int operations);

    /** The subject's confirmed (committed) usage; zero for a subject that has never committed. */
    QuotaUsage usage(String subject);

    /**
     * Releases any reservations still held for {@code subject}, returning the capacity reclaimed
     * ({@code commits}, {@code operations}) — the crash-recovery path (spec §13.2). A reservation is normally
     * {@linkplain Reservation#confirm() confirmed} or {@linkplain Reservation#cancel() cancelled}, but a node
     * that dies mid-commit leaves one held forever, permanently shrinking a cumulative budget. An operator
     * calls this once the subject has no commit in flight, so any held reservation is stale; committed usage
     * is untouched. The default reclaims nothing — only a durable (JDBC) quota holds a reservation that can
     * outlive a crash; an in-memory quota loses its reservations on restart.
     */
    default QuotaUsage reconcile(String subject) {
        return new QuotaUsage(0, 0);
    }

    /** A held reservation, settled exactly once by {@link #confirm()} or {@link #cancel()}. */
    interface Reservation {

        /** Makes the reservation permanent — call after the commit has landed. */
        void confirm();

        /** Returns the reserved capacity to the budget — call if the commit was rejected. */
        void cancel();
    }
}
