package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.api.quota.BranchQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import javax.sql.DataSource;

/**
 * Shared, database-backed branch-scoped {@link CommitQuota} (spec §13.2, §14.7) for horizontal
 * scale: every node points at one datasource, so a branch's budget is enforced fleet-wide. A thin
 * branch-scoped facade over the shared {@link JdbcKeyedQuota} engine on its own {@code branch_quota}
 * table — so branch keys never collide with identity, tenant, or project keys even in the same
 * database — throwing {@link BranchQuotaExceededException} when the budget is exhausted. The subject
 * is the composite {@code (project, branch)} key that {@link SecuredRepositoryService} supplies.
 * Uses only {@code java.sql}.
 */
public final class JdbcBranchQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = JdbcKeyedQuota.UNLIMITED;

    static final String TABLE = "branch_quota";

    private final JdbcKeyedQuota engine;

    public JdbcBranchQuota(DataSource dataSource, long maxCommits, long maxOperations) {
        this.engine = new JdbcKeyedQuota(dataSource, maxCommits, maxOperations, TABLE, "branch",
                BranchQuotaExceededException::new);
    }

    public static JdbcBranchQuota ofMaxOperations(DataSource dataSource, long maxOperations) {
        return new JdbcBranchQuota(dataSource, UNLIMITED, maxOperations);
    }

    public static JdbcBranchQuota ofMaxCommits(DataSource dataSource, long maxCommits) {
        return new JdbcBranchQuota(dataSource, maxCommits, UNLIMITED);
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
    public QuotaUsage reconcile(String branchKey) {
        return engine.reconcile(branchKey);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
