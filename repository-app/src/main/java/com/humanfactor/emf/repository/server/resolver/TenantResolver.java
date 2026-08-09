package com.humanfactor.emf.repository.server.resolver;
import com.humanfactor.emf.repository.server.quota.CommitQuota;

/**
 * Maps an authenticated identity to the tenant it belongs to (spec §13.2), so the tenant-scoped
 * {@link CommitQuota} can charge every commit to the right aggregate budget. A tenant is any
 * grouping over identities — an organization, a team, a billing account. Pluggable: the defaults
 * are {@link SingleTenantResolver} (everyone in one tenant) and {@link MapTenantResolver} (an
 * explicit membership map); a directory-backed resolver drops in behind the same seam.
 */
@FunctionalInterface
public interface TenantResolver {

    /** The tenant that {@code identity} belongs to; never {@code null}. */
    String tenantOf(String identity);
}
