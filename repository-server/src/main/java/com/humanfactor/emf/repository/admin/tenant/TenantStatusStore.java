package com.humanfactor.emf.repository.admin.tenant;

import com.humanfactor.emf.repository.api.admin.TenantStatus;

/**
 * Where a tenant's {@link TenantStatus} lives (production-readiness PROD-10).
 *
 * <p>This seam exists because the status was a {@code ConcurrentHashMap} field on {@link TenantLifecycle}, and
 * that is wrong in two ways a single-node test cannot see. A suspension did not survive a restart — bounce the
 * node and a tenant an operator had suspended came back writable — and it was invisible to every other node,
 * so in a fleet a suspend applied to whichever node happened to serve the admin call while the others kept
 * accepting writes. <b>Suspend is a containment action</b>; one that lapses on restart and applies to one node
 * of several is not containment.
 *
 * <p>The shred itself was never affected: it is durable because the salt tombstone is, which is exactly why
 * this gap survived — the dramatic half of the lifecycle was correct and the quiet half was not.
 */
public interface TenantStatusStore {

    /** The tenant's status, or {@code null} if it has never been provisioned. */
    TenantStatus status(String tenant);

    /** Records {@code status} for {@code tenant}, replacing any previous value. */
    void put(String tenant, TenantStatus status);

    /**
     * Records {@code status} only if the tenant is absent; returns the existing status when there was one.
     * The provision path uses this so two nodes racing to provision converge rather than both succeeding.
     */
    TenantStatus putIfAbsent(String tenant, TenantStatus status);
}
