package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.server.resolver.RoleResolver;
import com.humanfactor.emf.repository.api.quota.RoleQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * In-memory role-scoped {@link CommitQuota} (spec §10, §13.2, §14.7): a single-node cap on the total
 * commits and/or operations attributable to writers acting in a given <em>role</em>. A thin
 * role-scoped facade over the shared {@link InMemoryKeyedQuota} engine, keyed by the role subject a
 * {@link RoleResolver} supplies and throwing {@link RoleQuotaExceededException} when the budget is
 * exhausted. A limit of {@link #UNLIMITED} (-1) disables that dimension.
 */
public final class InMemoryRoleQuota implements CommitQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = InMemoryKeyedQuota.UNLIMITED;

    private final InMemoryKeyedQuota engine;

    public InMemoryRoleQuota(long maxCommits, long maxOperations) {
        this.engine = new InMemoryKeyedQuota(maxCommits, maxOperations, "role",
                RoleQuotaExceededException::new);
    }

    /** A quota that caps total operations per role, leaving the commit count unlimited. */
    public static InMemoryRoleQuota ofMaxOperations(long maxOperations) {
        return new InMemoryRoleQuota(UNLIMITED, maxOperations);
    }

    /** A quota that caps total commits per role, leaving the operation count unlimited. */
    public static InMemoryRoleQuota ofMaxCommits(long maxCommits) {
        return new InMemoryRoleQuota(maxCommits, UNLIMITED);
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
    public void reconfigure(long maxCommits, long maxOperations) {
        engine.reconfigure(maxCommits, maxOperations);
    }
}
