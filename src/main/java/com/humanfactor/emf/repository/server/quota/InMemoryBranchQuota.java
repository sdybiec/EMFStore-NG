package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.api.quota.BranchQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * In-memory branch-scoped {@link CommitQuota} (spec §13.2, §14.7): a single-node cap on the total
 * commits and/or operations one <em>branch</em> may accumulate. A thin branch-scoped facade over
 * the shared {@link InMemoryKeyedQuota} engine, throwing {@link BranchQuotaExceededException} when
 * the budget is exhausted. The subject is the composite {@code (project, branch)} key that
 * {@link SecuredRepositoryService} supplies, so each branch is budgeted independently. A limit of
 * {@link #UNLIMITED} (-1) disables that dimension.
 */
public final class InMemoryBranchQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = InMemoryKeyedQuota.UNLIMITED;

    private final InMemoryKeyedQuota engine;

    public InMemoryBranchQuota(long maxCommits, long maxOperations) {
        this.engine = new InMemoryKeyedQuota(maxCommits, maxOperations, "branch",
                BranchQuotaExceededException::new);
    }

    /** A quota that caps total operations per branch, leaving the commit count unlimited. */
    public static InMemoryBranchQuota ofMaxOperations(long maxOperations) {
        return new InMemoryBranchQuota(UNLIMITED, maxOperations);
    }

    /** A quota that caps total commits (history length) per branch, leaving operations unlimited. */
    public static InMemoryBranchQuota ofMaxCommits(long maxCommits) {
        return new InMemoryBranchQuota(maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String branchKey, int operations) {
        return engine.reserve(branchKey, operations);
    }

    @Override
    public QuotaUsage usage(String branchKey) {
        return engine.usage(branchKey);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
