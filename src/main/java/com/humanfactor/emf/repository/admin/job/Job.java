package com.humanfactor.emf.repository.admin.job;

/**
 * A read snapshot of an admin campaign job (production-readiness PROD-11): a long-running fleet action —
 * key-rotation→reencode, migration/rebaseline, bulk re-ACL, tenant-delete — tracked so it is <b>resumable</b>
 * (a {@code completed} checkpoint into a work-list of {@code total} items), <b>fleet-coordinated</b> (an
 * {@code owner} node holds a {@code leaseExpiry} lease so only one node runs it), <b>cancellable</b>
 * ({@code cancelRequested}), and <b>auditable</b>.
 *
 * <p>Immutable — the {@link JobStore} returns fresh snapshots; mutations are field-specific store methods so a
 * JDBC store maps them to {@code UPDATE} columns.
 */
public record Job(
        String id,
        String type,
        String target,
        JobStatus status,
        int total,
        int completed,
        boolean cancelRequested,
        String detail,
        String owner,
        long leaseExpiry) {

    /** A fresh PENDING job over a work-list of {@code total} items. */
    public static Job pending(String id, String type, String target, int total) {
        return new Job(id, type, target, JobStatus.PENDING, total, 0, false, "", null, 0L);
    }

    /** Remaining items to process from the current checkpoint. */
    public int remaining() {
        return Math.max(0, total - completed);
    }

    /** Whether {@code owner}'s lease is still live at {@code now}. */
    public boolean leaseLive(long now) {
        return owner != null && leaseExpiry > now;
    }
}
