package com.humanfactor.emf.repository.server;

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

    /**
     * Atomically reserves capacity for a pending commit of {@code operations} operations by
     * {@code subject}, throwing a quota-exceeded exception if it would exceed the budget. The
     * returned handle must be {@linkplain Reservation#confirm() confirmed} or
     * {@linkplain Reservation#cancel() cancelled}.
     */
    Reservation reserve(String subject, int operations);

    /** The subject's confirmed (committed) usage; zero for a subject that has never committed. */
    QuotaUsage usage(String subject);

    /** A held reservation, settled exactly once by {@link #confirm()} or {@link #cancel()}. */
    interface Reservation {

        /** Makes the reservation permanent — call after the commit has landed. */
        void confirm();

        /** Returns the reserved capacity to the budget — call if the commit was rejected. */
        void cancel();
    }
}
