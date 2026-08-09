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

    /**
     * Imports a received {@link MergeAuditExport}, verifying it against {@code expectedDigest} (held out of
     * band) before appending its events (spec §14.5) — the trusted path: a trail forged and re-sealed still
     * fails, because it cannot reproduce the original digest. Rejects a mismatch with
     * {@link MergeAuditIntegrityException}, leaving the log untouched. Returns the number of events appended.
     */
    public int importFrom(MergeAuditExport export, String expectedDigest) {
        if (!export.verify(expectedDigest)) {
            throw new MergeAuditIntegrityException(
                    "merge audit export does not match the expected digest " + expectedDigest);
        }
        return append(export);
    }

    /**
     * Imports a received {@link MergeAuditExport} after checking its own seal is self-consistent (spec §14.5)
     * — the convenience path for a trusted channel: it catches a partially corrupted export (its stored
     * canonical/digest no longer matches its events) but, without an out-of-band digest, cannot detect a
     * wholly re-sealed forgery. Rejects an inconsistent export with {@link MergeAuditIntegrityException}.
     */
    public int importFrom(MergeAuditExport export) {
        if (!export.isIntact()) {
            throw new MergeAuditIntegrityException("merge audit export failed its integrity seal");
        }
        return append(export);
    }

    private int append(MergeAuditExport export) {
        events.addAll(export.events());
        return export.events().size();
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
