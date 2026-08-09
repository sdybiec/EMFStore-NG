package com.humanfactor.emf.repository.crypto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** In-memory, append-only, queryable {@link KeyUsageLog} (spec §14.5). */
public final class InMemoryKeyUsageLog implements KeyUsageLog {

    private final List<KeyUsageEvent> events = Collections.synchronizedList(new ArrayList<>());

    @Override
    public void record(KeyUsageEvent event) {
        events.add(event);
    }

    /** Every recorded event, in order. */
    public List<KeyUsageEvent> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    /** The events for one tenant's key, in order. */
    public List<KeyUsageEvent> eventsFor(String tenant) {
        synchronized (events) {
            List<KeyUsageEvent> filtered = new ArrayList<>();
            for (KeyUsageEvent event : events) {
                if (event.tenant().equals(tenant)) {
                    filtered.add(event);
                }
            }
            return List.copyOf(filtered);
        }
    }
}
