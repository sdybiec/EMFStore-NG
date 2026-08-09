package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.server.resolver.RoleResolver;

import javax.sql.DataSource;
import com.humanfactor.emf.repository.api.quota.RoleQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * Shared, database-backed role-scoped {@link CommitQuota} (spec §10, §13.2, §14.7) for horizontal
 * scale: every node points at one datasource, so a role's budget is enforced fleet-wide. A thin
 * role-scoped facade over the shared {@link JdbcKeyedQuota} engine on its own {@code role_quota}
 * table — so role keys never collide with identity, tenant, project, or branch keys even in the same
 * database — throwing {@link RoleQuotaExceededException} when the budget is exhausted. The subject is
 * the role a {@link RoleResolver} supplies. Uses only {@code java.sql}.
 */
public final class JdbcRoleQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = JdbcKeyedQuota.UNLIMITED;

    static final String TABLE = "role_quota";

    private final JdbcKeyedQuota engine;

    public JdbcRoleQuota(DataSource dataSource, long maxCommits, long maxOperations) {
        this.engine = new JdbcKeyedQuota(dataSource, maxCommits, maxOperations, TABLE, "role",
                RoleQuotaExceededException::new);
    }

    public static JdbcRoleQuota ofMaxOperations(DataSource dataSource, long maxOperations) {
        return new JdbcRoleQuota(dataSource, UNLIMITED, maxOperations);
    }

    public static JdbcRoleQuota ofMaxCommits(DataSource dataSource, long maxCommits) {
        return new JdbcRoleQuota(dataSource, maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String role, int operations) {
        return engine.reserve(role, operations);
    }

    @Override
    public QuotaUsage usage(String role) {
        return engine.usage(role);
    }

    @Override
    public QuotaUsage reconcile(String role) {
        return engine.reconcile(role);
    }

    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
