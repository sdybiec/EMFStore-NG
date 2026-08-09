package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.TenantQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import javax.sql.DataSource;

/**
 * Shared, database-backed tenant-scoped {@link CommitQuota} (spec §13.2, §14.7) for horizontal
 * scale: every node points at one datasource, so a tenant's aggregate budget is enforced fleet-wide
 * across all of its identities and all server instances. A thin tenant-scoped facade over the
 * shared {@link JdbcKeyedQuota} engine on its own {@code tenant_quota} table — so tenant keys never
 * collide with identity keys even in the same database — throwing {@link TenantQuotaExceededException}
 * when the budget is exhausted. Uses only {@code java.sql}.
 */
public final class JdbcTenantQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = JdbcKeyedQuota.UNLIMITED;

    static final String TABLE = "tenant_quota";

    private final JdbcKeyedQuota engine;

    public JdbcTenantQuota(DataSource dataSource, long maxCommits, long maxOperations) {
        this.engine = new JdbcKeyedQuota(dataSource, maxCommits, maxOperations, TABLE, "tenant",
                TenantQuotaExceededException::new);
    }

    public static JdbcTenantQuota ofMaxOperations(DataSource dataSource, long maxOperations) {
        return new JdbcTenantQuota(dataSource, UNLIMITED, maxOperations);
    }

    public static JdbcTenantQuota ofMaxCommits(DataSource dataSource, long maxCommits) {
        return new JdbcTenantQuota(dataSource, maxCommits, UNLIMITED);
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
    public QuotaUsage reconcile(String tenant) {
        return engine.reconcile(tenant);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
