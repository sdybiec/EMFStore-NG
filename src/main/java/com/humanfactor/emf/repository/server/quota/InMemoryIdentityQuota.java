package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.api.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * In-memory {@link IdentityQuota} (spec §13.2, §14.7): a single-node per-identity cap on total
 * commits and/or total operations. A thin identity-scoped facade over the shared
 * {@link InMemoryKeyedQuota} engine — it fixes the subject to the authenticated identity and throws
 * {@link IdentityQuotaExceededException} when the budget is exhausted. A limit of {@link #UNLIMITED}
 * (-1) disables that dimension.
 */
public final class InMemoryIdentityQuota implements IdentityQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = InMemoryKeyedQuota.UNLIMITED;

    private final InMemoryKeyedQuota engine;

    public InMemoryIdentityQuota(long maxCommits, long maxOperations) {
        this.engine = new InMemoryKeyedQuota(maxCommits, maxOperations, "identity",
                IdentityQuotaExceededException::new);
    }

    /** A quota that caps total operations per identity, leaving the commit count unlimited. */
    public static InMemoryIdentityQuota ofMaxOperations(long maxOperations) {
        return new InMemoryIdentityQuota(UNLIMITED, maxOperations);
    }

    /** A quota that caps total commits per identity, leaving the operation count unlimited. */
    public static InMemoryIdentityQuota ofMaxCommits(long maxCommits) {
        return new InMemoryIdentityQuota(maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String identity, int operations) {
        return engine.reserve(identity, operations);
    }

    @Override
    public QuotaUsage usage(String identity) {
        return engine.usage(identity);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
