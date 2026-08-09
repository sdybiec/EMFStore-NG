package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.api.quota.TenantQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * In-memory tenant-scoped {@link CommitQuota} (spec §13.2, §14.7): a single-node aggregate cap on
 * the total commits and/or operations of a whole <em>tenant</em> — shared across every identity in
 * it. A thin tenant-scoped facade over the shared {@link InMemoryKeyedQuota} engine, keyed by
 * tenant id and throwing {@link TenantQuotaExceededException} when the budget is exhausted. A limit
 * of {@link #UNLIMITED} (-1) disables that dimension.
 */
public final class InMemoryTenantQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = InMemoryKeyedQuota.UNLIMITED;

    private final InMemoryKeyedQuota engine;

    public InMemoryTenantQuota(long maxCommits, long maxOperations) {
        this.engine = new InMemoryKeyedQuota(maxCommits, maxOperations, "tenant",
                TenantQuotaExceededException::new);
    }

    /** A quota that caps total operations per tenant, leaving the commit count unlimited. */
    public static InMemoryTenantQuota ofMaxOperations(long maxOperations) {
        return new InMemoryTenantQuota(UNLIMITED, maxOperations);
    }

    /** A quota that caps total commits per tenant, leaving the operation count unlimited. */
    public static InMemoryTenantQuota ofMaxCommits(long maxCommits) {
        return new InMemoryTenantQuota(maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String tenant, int operations) {
        return engine.reserve(tenant, operations);
    }

    @Override
    public QuotaUsage usage(String tenant) {
        return engine.usage(tenant);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
