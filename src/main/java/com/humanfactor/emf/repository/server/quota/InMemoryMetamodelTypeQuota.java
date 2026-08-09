package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.api.quota.MetamodelTypeQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * In-memory per-metamodel-type {@link CommitQuota} (spec §4.1, §13.2, §14.7): a single-node cap on
 * how many operations may touch elements of a given metamodel type (EClass). A thin facade over the
 * shared {@link InMemoryKeyedQuota} engine, keyed by the metamodel type name and throwing
 * {@link MetamodelTypeQuotaExceededException} when the budget is exhausted. A limit of
 * {@link #UNLIMITED} (-1) disables that dimension.
 */
public final class InMemoryMetamodelTypeQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = InMemoryKeyedQuota.UNLIMITED;

    private final InMemoryKeyedQuota engine;

    public InMemoryMetamodelTypeQuota(long maxCommits, long maxOperations) {
        this.engine = new InMemoryKeyedQuota(maxCommits, maxOperations, "metamodel type",
                MetamodelTypeQuotaExceededException::new);
    }

    /** Caps total operations touching a type, leaving the per-type commit count unlimited. */
    public static InMemoryMetamodelTypeQuota ofMaxOperations(long maxOperations) {
        return new InMemoryMetamodelTypeQuota(UNLIMITED, maxOperations);
    }

    /** Caps the number of commits that may touch a given type, leaving operations unlimited. */
    public static InMemoryMetamodelTypeQuota ofMaxCommits(long maxCommits) {
        return new InMemoryMetamodelTypeQuota(maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String metamodelType, int operations) {
        return engine.reserve(metamodelType, operations);
    }

    @Override
    public QuotaUsage usage(String metamodelType) {
        return engine.usage(metamodelType);
    }
}
