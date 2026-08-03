package com.humanfactor.emf.repository.server;

/**
 * Identity-keyed commit quota (spec §13.2, §14.7): a cumulative budget on how much an authenticated
 * identity may write — total commits and/or total operations — enforced in the secured commit path
 * regardless of which project the commit targets. Unlike the per-project {@code QuotaPolicy} and
 * unlike the short-window rate limiter, this is a lifetime budget attributed to <em>who</em> is
 * writing, so a single principal cannot exhaust shared storage across every project it can reach.
 *
 * <p>Enforcement is a two-phase reservation so it is both race-safe and refunded on failure:
 * {@link #reserve} atomically checks the incoming commit against the budget and holds capacity for
 * it; the caller then {@linkplain Reservation#confirm() confirms} the reservation once the commit
 * actually lands, or {@linkplain Reservation#cancel() cancels} it if the commit is rejected (e.g. a
 * stale base) — so a failed commit consumes no quota, and two concurrent commits from the same
 * identity cannot both slip past a bare pre-check.
 *
 * <p>SPI with an in-memory default ({@link InMemoryIdentityQuota}, or the no-op
 * {@link UnlimitedIdentityQuota}) and a shared production binding ({@link JdbcIdentityQuota}) that
 * enforces one budget fleet-wide.
 */
public interface IdentityQuota {

    /**
     * Atomically reserves capacity for a pending commit of {@code operations} operations by
     * {@code identity}, throwing {@link IdentityQuotaExceededException} if it would exceed the
     * budget. The returned handle must be {@linkplain Reservation#confirm() confirmed} or
     * {@linkplain Reservation#cancel() cancelled}.
     */
    Reservation reserve(String identity, int operations);

    /** The identity's confirmed (committed) usage; zero for an identity that has never committed. */
    QuotaUsage usage(String identity);

    /** A held reservation, settled exactly once by {@link #confirm()} or {@link #cancel()}. */
    interface Reservation {

        /** Makes the reservation permanent — call after the commit has landed. */
        void confirm();

        /** Returns the reserved capacity to the budget — call if the commit was rejected. */
        void cancel();
    }
}
