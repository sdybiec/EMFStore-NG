package com.humanfactor.emf.repository.crypto;

/**
 * The sink an {@link AuditingTenantKeyring} writes each {@link KeyUsageEvent} to (spec §14.5, §13.5).
 * A single-method seam so it can be an in-memory queryable store ({@link InMemoryKeyUsageLog}) or a
 * lambda that forwards each event onward — for instance into the server's audit-log-shipping pipeline
 * so key usage rides the same append-only, SIEM-shipped trail as privileged administrative actions.
 */
@FunctionalInterface
public interface KeyUsageLog {

    /** Records one key-use event. Must not throw in a way that fails the underlying crypto operation. */
    void record(KeyUsageEvent event);
}
