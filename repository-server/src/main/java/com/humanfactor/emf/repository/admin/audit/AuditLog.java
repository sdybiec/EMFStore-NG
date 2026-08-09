package com.humanfactor.emf.repository.admin.audit;

import com.humanfactor.emf.repository.api.admin.AuditEvent;

import java.util.ArrayList;
import java.util.List;

/** Append-only, queryable audit log of privileged actions (spec §13.5). */
public interface AuditLog {

    void record(AuditEvent event);

    /** Every recorded event, oldest first. */
    List<AuditEvent> events();

    /**
     * The most recent {@code limit} events, <b>newest first</b> — the bounded read an operator uses when the
     * log is durable and large (a fleet-wide {@link JdbcAuditLog} may hold far more than one screen). The
     * default derives it from {@link #events()}; a durable log overrides it with a bounded query.
     */
    default List<AuditEvent> recent(int limit) {
        List<AuditEvent> all = events();
        List<AuditEvent> out = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            out.add(all.get(i));
        }
        return out;
    }
}
