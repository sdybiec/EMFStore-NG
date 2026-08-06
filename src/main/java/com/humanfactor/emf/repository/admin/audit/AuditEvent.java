package com.humanfactor.emf.repository.admin.audit;

/**
 * One append-only audit record of a privileged action (spec §13.1, §13.5): who did what,
 * to which target, when.
 */
public record AuditEvent(String actor, long timestamp, String action, String target, String detail) {
}
