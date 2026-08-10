package com.humanfactor.emf.repository.admin.tenant;
import com.humanfactor.emf.repository.api.admin.TenantStatus;

/**
 * Thrown when a write is attempted for a tenant that is not {@link TenantStatus#ACTIVE} (production-readiness
 * PROD-10) — suspended (a reversible hold) or deleted. Wire {@link TenantLifecycle#requireWritable} into the
 * commit path to enforce it.
 */
public final class TenantNotWritableException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final TenantStatus status;

    public TenantNotWritableException(String tenant, TenantStatus status) {
        super("tenant '" + tenant + "' is not writable (status=" + status + ")");
        this.status = status;
    }

    public TenantStatus status() {
        return status;
    }
}
