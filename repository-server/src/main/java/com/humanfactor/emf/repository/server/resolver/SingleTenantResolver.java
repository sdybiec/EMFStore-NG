package com.humanfactor.emf.repository.server.resolver;

/**
 * The default {@link TenantResolver} (spec §13.2): places every identity in one tenant. With the
 * no-op tenant quota this is inert; paired with a real budget it makes the tenant cap a single
 * server-wide ceiling. Useful for single-tenant deployments and as a safe default.
 */
public final class SingleTenantResolver implements TenantResolver {

    /** The tenant id used when none is specified. */
    public static final String DEFAULT_TENANT = "default";

    private final String tenant;

    public SingleTenantResolver() {
        this(DEFAULT_TENANT);
    }

    public SingleTenantResolver(String tenant) {
        this.tenant = tenant;
    }

    @Override
    public String tenantOf(String identity) {
        return tenant;
    }
}
