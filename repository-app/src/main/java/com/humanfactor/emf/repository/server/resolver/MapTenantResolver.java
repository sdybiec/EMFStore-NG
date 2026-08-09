package com.humanfactor.emf.repository.server.resolver;

import java.util.Map;

/**
 * A {@link TenantResolver} backed by an explicit identity → tenant membership map (spec §13.2),
 * with a fallback tenant for identities not listed. A simple, dependency-free stand-in for a
 * directory- or claims-backed resolver.
 */
public final class MapTenantResolver implements TenantResolver {

    private final Map<String, String> membership;
    private final String fallbackTenant;

    public MapTenantResolver(Map<String, String> membership, String fallbackTenant) {
        if (fallbackTenant == null) {
            throw new IllegalArgumentException("fallbackTenant must not be null");
        }
        this.membership = Map.copyOf(membership);
        this.fallbackTenant = fallbackTenant;
    }

    @Override
    public String tenantOf(String identity) {
        return membership.getOrDefault(identity, fallbackTenant);
    }
}
