package com.humanfactor.emf.repository.clientkit;

import java.util.List;

/**
 * A whole-workspace storage report (ADR&nbsp;0016 FO-1) — the desktop counterpart to the web kit's {@code StorageReport}.
 * Combines the per-project {@link WorkspaceUsage} rows with the local attachment cache's live byte footprint. Produced
 * by {@code WorkspaceAdmin.usage()}.
 *
 * @param projects        the per-project usage rows
 * @param blobCacheBytes  the {@code LocalBlobCache} footprint in bytes (0 when no {@code BlobService} is wired)
 */
public record WorkspaceStorageReport(List<WorkspaceUsage> projects, long blobCacheBytes) {

    /** The number of locally-checked-out projects. */
    public int projectCount() {
        return projects.size();
    }

    /** The total uncommitted operations across the open projects (closed projects contribute 0 — see {@link WorkspaceUsage}). */
    public int totalPendingOperations() {
        return projects.stream().mapToInt(WorkspaceUsage::pendingOperations).sum();
    }
}
