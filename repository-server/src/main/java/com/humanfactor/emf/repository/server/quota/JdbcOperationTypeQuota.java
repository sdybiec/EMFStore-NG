package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.OperationTypeQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import javax.sql.DataSource;

/**
 * Shared, database-backed per-operation-type {@link CommitQuota} (spec §4.2, §13.2, §14.7) for
 * horizontal scale: every node points at one datasource, so a type's budget is enforced fleet-wide.
 * A thin facade over the shared {@link JdbcKeyedQuota} engine on its own {@code op_type_quota} table
 * — so operation-type keys never collide with the other scopes even in the same database — throwing
 * {@link OperationTypeQuotaExceededException} when the budget is exhausted. The subject is the type
 * key an {@link OperationClassifier} supplies. Uses only {@code java.sql}.
 */
public final class JdbcOperationTypeQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = JdbcKeyedQuota.UNLIMITED;

    static final String TABLE = "op_type_quota";

    private final JdbcKeyedQuota engine;

    public JdbcOperationTypeQuota(DataSource dataSource, long maxCommits, long maxOperations) {
        this.engine = new JdbcKeyedQuota(dataSource, maxCommits, maxOperations, TABLE, "operation type",
                OperationTypeQuotaExceededException::new);
    }

    public static JdbcOperationTypeQuota ofMaxOperations(DataSource dataSource, long maxOperations) {
        return new JdbcOperationTypeQuota(dataSource, UNLIMITED, maxOperations);
    }

    public static JdbcOperationTypeQuota ofMaxCommits(DataSource dataSource, long maxCommits) {
        return new JdbcOperationTypeQuota(dataSource, maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String operationType, int operations) {
        return engine.reserve(operationType, operations);
    }

    @Override
    public QuotaUsage usage(String operationType) {
        return engine.usage(operationType);
    }

    @Override
    public QuotaUsage reconcile(String operationType) {
        return engine.reconcile(operationType);
    }
}
