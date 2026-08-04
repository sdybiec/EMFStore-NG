package com.humanfactor.emf.repository.merge;

/**
 * The sink a merge-audited sync writes each {@link MergeAuditEvent} to (spec §9, §14.5). A single-method
 * seam so it can be an in-memory queryable store ({@link InMemoryMergeAuditLog}) or a lambda that forwards
 * each event onward — for instance into the server's audit-log-shipping pipeline, so a client's merge
 * resolutions ride the same append-only, SIEM-shipped trail as privileged administrative actions.
 */
@FunctionalInterface
public interface MergeAuditLog {

    /** Records one merge outcome. Must not throw in a way that fails the sync. */
    void record(MergeAuditEvent event);
}
