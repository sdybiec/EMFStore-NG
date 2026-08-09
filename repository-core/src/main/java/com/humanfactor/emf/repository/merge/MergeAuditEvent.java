package com.humanfactor.emf.repository.merge;

import java.util.List;

/**
 * One append-only record of a merge/update the client resolved (spec §9, §14.5): its outcome
 * ({@code "merged"}, {@code "updated"}, {@code "up-to-date"}, or {@code "conflict"} for an aborted merge),
 * when, the base version it moved from and to, each hard conflict and how it was resolved, and which
 * resources the resolved merge rewrote. This is the trail that answers, after the fact, <em>which side of a
 * conflict a client kept</em> — the security- and provenance-relevant signal, since a merge silently
 * discards one side of every hard collision.
 */
public record MergeAuditEvent(String outcome, long timestamp, String fromVersion, String toVersion,
                              List<ConflictRecord> conflicts, List<String> rewritten) {

    public MergeAuditEvent {
        conflicts = List.copyOf(conflicts);
        rewritten = List.copyOf(rewritten);
    }

    /** Whether this merge was aborted (a hard conflict the resolver declined to resolve). */
    public boolean aborted() {
        return "conflict".equals(outcome);
    }

    /**
     * One resolved hard conflict: the local and incoming operations' target element ids, and the
     * {@code choice} made — {@code "ACCEPT_LOCAL"}, {@code "ACCEPT_INCOMING"}, or {@code "ABORT"}.
     */
    public record ConflictRecord(List<String> localElements, List<String> incomingElements, String choice) {

        public ConflictRecord {
            localElements = List.copyOf(localElements);
            incomingElements = List.copyOf(incomingElements);
        }
    }
}
