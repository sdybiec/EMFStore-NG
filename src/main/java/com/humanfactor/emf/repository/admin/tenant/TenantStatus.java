package com.humanfactor.emf.repository.admin.tenant;

/**
 * Lifecycle state of a tenant (production-readiness PROD-10).
 *
 * <ul>
 *   <li>{@link #ACTIVE} — reads and writes allowed.</li>
 *   <li>{@link #SUSPENDED} — writes blocked, <b>data kept</b> (a reversible hold, e.g. non-payment).</li>
 *   <li>{@link #DELETED} — crypto-shredded: keys and escrow destroyed, the encrypted history permanently
 *       unreadable. Terminal and irreversible.</li>
 * </ul>
 */
public enum TenantStatus {
    ACTIVE, SUSPENDED, DELETED
}
