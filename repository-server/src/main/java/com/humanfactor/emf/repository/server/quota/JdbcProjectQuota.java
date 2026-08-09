package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.ProjectQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import javax.sql.DataSource;

/**
 * Shared, database-backed project-scoped {@link CommitQuota} (spec §13.2, §14.7) for horizontal
 * scale: every node points at one datasource, so a project's budget is enforced fleet-wide across
 * all server instances. A thin project-scoped facade over the shared {@link JdbcKeyedQuota} engine
 * on its own {@code project_quota} table — so project keys never collide with identity or tenant
 * keys even in the same database — throwing {@link ProjectQuotaExceededException} when the budget is
 * exhausted. Uses only {@code java.sql}.
 */
public final class JdbcProjectQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = JdbcKeyedQuota.UNLIMITED;

    static final String TABLE = "project_quota";

    private final JdbcKeyedQuota engine;

    public JdbcProjectQuota(DataSource dataSource, long maxCommits, long maxOperations) {
        this.engine = new JdbcKeyedQuota(dataSource, maxCommits, maxOperations, TABLE, "project",
                ProjectQuotaExceededException::new);
    }

    public static JdbcProjectQuota ofMaxOperations(DataSource dataSource, long maxOperations) {
        return new JdbcProjectQuota(dataSource, UNLIMITED, maxOperations);
    }

    public static JdbcProjectQuota ofMaxCommits(DataSource dataSource, long maxCommits) {
        return new JdbcProjectQuota(dataSource, maxCommits, UNLIMITED);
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
    public QuotaUsage reconcile(String projectId) {
        return engine.reconcile(projectId);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
