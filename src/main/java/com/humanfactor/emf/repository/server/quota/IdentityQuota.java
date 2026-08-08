package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;

/**
 * Identity-keyed commit quota (spec §13.2, §14.7): a {@link CommitQuota} whose subject is the
 * authenticated identity, so a single principal cannot exhaust shared storage across every project
 * it can reach. See {@link CommitQuota} for the reserve/confirm/cancel contract.
 *
 * <p>SPI with an in-memory default ({@link InMemoryIdentityQuota}, or the no-op
 * {@link UnlimitedIdentityQuota}) and a shared production binding ({@link JdbcIdentityQuota}) that
 * enforces one budget fleet-wide. The parallel tenant-scoped quota (an aggregate budget over all
 * identities in a tenant) uses the same {@link CommitQuota} contract — see
 * {@link SecuredRepositoryService#withTenantQuota}.
 */
public interface IdentityQuota extends CommitQuota {

    /** Sentinel disabling a dimension (no cap). */
    long UNLIMITED = -1L;

    /**
     * Retunes the per-identity budget at runtime — an operator raising or lowering the cap live (through the
     * mutable {@code vellum.identity.max-*} keys) without a restart. Applies to the next reservation; already
     * confirmed usage is untouched, and a lowered cap simply rejects new commits until usage falls back under
     * it. Optional — the default rejects it, so an implementation that cannot retune is explicit.
     */
    default void reconfigure(long maxCommits, long maxOperations) {
        throw new UnsupportedOperationException("this IdentityQuota does not support runtime reconfigure");
    }
}
