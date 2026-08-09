package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.api.quota.ProjectQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * In-memory project-scoped {@link CommitQuota} (spec §13.2, §14.7): a single-node cap on the total
 * commits and/or operations one <em>project</em> may accumulate, regardless of who writes them — a
 * bound on the size of a project's history. A thin project-scoped facade over the shared
 * {@link InMemoryKeyedQuota} engine, keyed by project id and throwing
 * {@link ProjectQuotaExceededException} when the budget is exhausted. A limit of {@link #UNLIMITED}
 * (-1) disables that dimension.
 */
public final class InMemoryProjectQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = InMemoryKeyedQuota.UNLIMITED;

    private final InMemoryKeyedQuota engine;

    public InMemoryProjectQuota(long maxCommits, long maxOperations) {
        this.engine = new InMemoryKeyedQuota(maxCommits, maxOperations, "project",
                ProjectQuotaExceededException::new);
    }

    /** A quota that caps total operations per project, leaving the commit count unlimited. */
    public static InMemoryProjectQuota ofMaxOperations(long maxOperations) {
        return new InMemoryProjectQuota(UNLIMITED, maxOperations);
    }

    /** A quota that caps total commits (history length) per project, leaving operations unlimited. */
    public static InMemoryProjectQuota ofMaxCommits(long maxCommits) {
        return new InMemoryProjectQuota(maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String projectId, int operations) {
        return engine.reserve(projectId, operations);
    }

    @Override
    public QuotaUsage usage(String projectId) {
        return engine.usage(projectId);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
