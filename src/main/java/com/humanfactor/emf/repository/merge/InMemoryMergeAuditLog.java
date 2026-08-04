package com.humanfactor.emf.repository.merge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** In-memory, append-only, queryable {@link MergeAuditLog} (spec §9, §14.5). */
public final class InMemoryMergeAuditLog implements MergeAuditLog {

    private final List<MergeAuditEvent> events = Collections.synchronizedList(new ArrayList<>());

    @Override
    public void record(MergeAuditEvent event) {
        events.add(event);
    }

    /** Every recorded event, in order. */
    public List<MergeAuditEvent> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    /** A portable, digest-sealed export of the whole trail (spec §14.5), SHA-256. */
    public MergeAuditExport export() {
        return MergeAuditExport.of(events());
    }

    /** A portable, digest-sealed export of the whole trail, sealed with the named digest algorithm. */
    public MergeAuditExport export(String algorithm) {
        return MergeAuditExport.of(events(), algorithm);
    }

    /** The merges that were aborted (a hard conflict left unresolved), in order. */
    public List<MergeAuditEvent> aborted() {
        synchronized (events) {
            List<MergeAuditEvent> filtered = new ArrayList<>();
            for (MergeAuditEvent event : events) {
                if (event.aborted()) {
                    filtered.add(event);
                }
            }
            return List.copyOf(filtered);
        }
    }
}
