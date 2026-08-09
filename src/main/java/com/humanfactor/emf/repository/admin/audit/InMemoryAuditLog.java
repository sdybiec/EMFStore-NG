package com.humanfactor.emf.repository.admin.audit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import com.humanfactor.emf.repository.api.admin.AuditEvent;

/** In-memory append-only {@link AuditLog}. */
public final class InMemoryAuditLog implements AuditLog {

    private final List<AuditEvent> events = Collections.synchronizedList(new ArrayList<>());

    @Override
    public void record(AuditEvent event) {
        events.add(event);
    }

    @Override
    public List<AuditEvent> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }
}
