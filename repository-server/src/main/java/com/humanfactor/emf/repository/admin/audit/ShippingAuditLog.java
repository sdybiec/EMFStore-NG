package com.humanfactor.emf.repository.admin.audit;

import com.humanfactor.emf.repository.api.admin.AuditEvent;

import java.util.List;
import java.util.function.Consumer;

/**
 * An {@link AuditLog} that both retains events locally (for querying) and ships each one to an
 * external {@link AuditSink} (spec §13.5) — the audit-log-shipping decorator. It records to the
 * delegate <em>first</em>, so a local, queryable copy is never lost, then forwards to the sink.
 *
 * <p>Shipping is best-effort: a sink outage must not turn a successfully-audited administrative
 * action into a failure (the action has already happened by the time it is recorded). Delivery
 * failures are handed to the {@code onShipError} callback (dropped by default); a deployment that
 * needs a fail-closed guarantee supplies a durable, retrying sink.
 */
public final class ShippingAuditLog implements AuditLog {

    private final AuditLog delegate;
    private final AuditSink sink;
    private final Consumer<RuntimeException> onShipError;

    public ShippingAuditLog(AuditLog delegate, AuditSink sink) {
        this(delegate, sink, e -> { /* best-effort: swallow delivery failures */ });
    }

    public ShippingAuditLog(AuditLog delegate, AuditSink sink, Consumer<RuntimeException> onShipError) {
        this.delegate = delegate;
        this.sink = sink;
        this.onShipError = onShipError;
    }

    @Override
    public void record(AuditEvent event) {
        delegate.record(event); // local retention first — the queryable copy is authoritative
        try {
            sink.ship(event);
        } catch (RuntimeException e) {
            onShipError.accept(e);
        }
    }

    @Override
    public List<AuditEvent> events() {
        return delegate.events();
    }
}
