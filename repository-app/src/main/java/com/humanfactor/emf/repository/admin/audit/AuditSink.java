package com.humanfactor.emf.repository.admin.audit;
import com.humanfactor.emf.repository.api.admin.AuditEvent;

/**
 * An external destination for audit events (spec §13.5): a durable file, a log collector, a
 * SIEM. Wrapped by {@link ShippingAuditLog} so every recorded {@link AuditEvent} is forwarded off
 * the node as it happens, giving a tamper-evident record that survives the process. The shipped
 * format is the sink's own concern ({@link JsonLinesAuditSink} emits newline-delimited JSON).
 */
@FunctionalInterface
public interface AuditSink {

    /** Forwards one event to the external destination; may throw on a delivery failure. */
    void ship(AuditEvent event);
}
