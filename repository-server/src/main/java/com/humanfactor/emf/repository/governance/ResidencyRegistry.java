package com.humanfactor.emf.repository.governance;

import com.humanfactor.emf.repository.security.ResidencyViolationException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Data-residency controls (production-readiness PROD-16): pins each tenant to a region and enforces that its
 * data is only served from that region. A node in region {@code eu-west} calls {@link #requireRegion} for a
 * tenant before serving it; if the tenant is pinned to {@code us-east}, the request is refused rather than
 * silently serving regulated data from the wrong jurisdiction. Deploy region-local fleets, each configured
 * with its own region, over region-local stores; residency then holds by construction and this guard is the
 * belt-and-braces check.
 */
public final class ResidencyRegistry {

    private final String thisRegion;
    private final Map<String, String> tenantRegion = new ConcurrentHashMap<>();

    /** @param thisRegion the region this node runs in — the one it is allowed to serve. */
    public ResidencyRegistry(String thisRegion) {
        this.thisRegion = thisRegion;
    }

    /** Pins {@code tenant} to {@code region}. */
    public ResidencyRegistry pin(String tenant, String region) {
        tenantRegion.put(tenant, region);
        return this;
    }

    /** The region a tenant is pinned to, or {@code null} if unpinned. */
    public String regionOf(String tenant) {
        return tenantRegion.get(tenant);
    }

    /** Whether this node may serve {@code tenant} (unpinned tenants are servable anywhere). */
    public boolean servable(String tenant) {
        String pinned = tenantRegion.get(tenant);
        return pinned == null || pinned.equals(thisRegion);
    }

    /**
     * Guards a request: throws {@link ResidencyViolationException} if {@code tenant} is pinned to a different
     * region than this node's. Call it before serving a tenant's data.
     */
    public void requireServable(String tenant) {
        String pinned = tenantRegion.get(tenant);
        if (pinned != null && !pinned.equals(thisRegion)) {
            throw new ResidencyViolationException(tenant, pinned, thisRegion);
        }
    }
}
