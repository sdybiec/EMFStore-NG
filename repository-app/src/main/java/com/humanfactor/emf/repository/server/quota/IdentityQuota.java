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
    // Budget reconfigure + the UNLIMITED sentinel are inherited from CommitQuota; the identity quota's
    // budget is also driven by the mutable vellum.identity.max-* keys (docs/config-reference.md).
}
