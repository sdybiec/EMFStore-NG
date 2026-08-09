package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.MetamodelTypeQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import javax.sql.DataSource;

/**
 * Shared, database-backed per-metamodel-type {@link CommitQuota} (spec §4.1, §13.2, §14.7) for
 * horizontal scale: every node points at one datasource, so a type's budget is enforced fleet-wide.
 * A thin facade over the shared {@link JdbcKeyedQuota} engine on its own {@code metamodel_type_quota}
 * table — so metamodel-type keys never collide with the other scopes even in the same database —
 * throwing {@link MetamodelTypeQuotaExceededException} when the budget is exhausted. Uses only
 * {@code java.sql}.
 */
public final class JdbcMetamodelTypeQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = JdbcKeyedQuota.UNLIMITED;

    static final String TABLE = "metamodel_type_quota";

    private final JdbcKeyedQuota engine;

    public JdbcMetamodelTypeQuota(DataSource dataSource, long maxCommits, long maxOperations) {
        this.engine = new JdbcKeyedQuota(dataSource, maxCommits, maxOperations, TABLE, "metamodel type",
                MetamodelTypeQuotaExceededException::new);
    }

    public static JdbcMetamodelTypeQuota ofMaxOperations(DataSource dataSource, long maxOperations) {
        return new JdbcMetamodelTypeQuota(dataSource, UNLIMITED, maxOperations);
    }

    public static JdbcMetamodelTypeQuota ofMaxCommits(DataSource dataSource, long maxCommits) {
        return new JdbcMetamodelTypeQuota(dataSource, maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String metamodelType, int operations) {
        return engine.reserve(metamodelType, operations);
    }

    @Override
    public QuotaUsage usage(String metamodelType) {
        return engine.usage(metamodelType);
    }

    @Override
    public QuotaUsage reconcile(String metamodelType) {
        return engine.reconcile(metamodelType);
    }
}
