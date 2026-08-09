package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import javax.sql.DataSource;

/**
 * Shared, database-backed {@link IdentityQuota} (spec §13.2, §14.7) for horizontal scale: every
 * node points at one datasource, so an identity's budget is enforced fleet-wide — a principal
 * cannot dodge its cap by spreading commits across server instances. A thin identity-scoped facade
 * over the shared {@link JdbcKeyedQuota} engine (table {@code identity_quota}), throwing
 * {@link IdentityQuotaExceededException} when the budget is exhausted. Uses only {@code java.sql}.
 */
public final class JdbcIdentityQuota implements IdentityQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = JdbcKeyedQuota.UNLIMITED;

    static final String TABLE = "identity_quota";

    private final JdbcKeyedQuota engine;

    public JdbcIdentityQuota(DataSource dataSource, long maxCommits, long maxOperations) {
        this.engine = new JdbcKeyedQuota(dataSource, maxCommits, maxOperations, TABLE, "identity",
                IdentityQuotaExceededException::new);
    }

    public static JdbcIdentityQuota ofMaxOperations(DataSource dataSource, long maxOperations) {
        return new JdbcIdentityQuota(dataSource, UNLIMITED, maxOperations);
    }

    public static JdbcIdentityQuota ofMaxCommits(DataSource dataSource, long maxCommits) {
        return new JdbcIdentityQuota(dataSource, maxCommits, UNLIMITED);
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
    public QuotaUsage reconcile(String identity) {
        return engine.reconcile(identity);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
