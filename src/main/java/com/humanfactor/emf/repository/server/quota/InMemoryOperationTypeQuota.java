package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.api.quota.OperationTypeQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * In-memory per-operation-type {@link CommitQuota} (spec §4.2, §13.2, §14.7): a single-node cap on
 * how many operations of a given kind from the operation taxonomy may accumulate. A thin facade over
 * the shared {@link InMemoryKeyedQuota} engine, keyed by the operation type key an
 * {@link OperationClassifier} supplies and throwing {@link OperationTypeQuotaExceededException} when
 * the budget is exhausted. A limit of {@link #UNLIMITED} (-1) disables that dimension.
 */
public final class InMemoryOperationTypeQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = InMemoryKeyedQuota.UNLIMITED;

    private final InMemoryKeyedQuota engine;

    public InMemoryOperationTypeQuota(long maxCommits, long maxOperations) {
        this.engine = new InMemoryKeyedQuota(maxCommits, maxOperations, "operation type",
                OperationTypeQuotaExceededException::new);
    }

    /** Caps total operations per type, leaving the per-type commit count unlimited. */
    public static InMemoryOperationTypeQuota ofMaxOperations(long maxOperations) {
        return new InMemoryOperationTypeQuota(UNLIMITED, maxOperations);
    }

    /** Caps the number of commits that may include a given type, leaving operations unlimited. */
    public static InMemoryOperationTypeQuota ofMaxCommits(long maxCommits) {
        return new InMemoryOperationTypeQuota(maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String operationType, int operations) {
        return engine.reserve(operationType, operations);
    }

    @Override
    public QuotaUsage usage(String operationType) {
        return engine.usage(operationType);
    }
}
