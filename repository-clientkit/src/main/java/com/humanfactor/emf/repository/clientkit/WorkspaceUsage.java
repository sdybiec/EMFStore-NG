package com.humanfactor.emf.repository.clientkit;

/**
 * Per-project local-storage accounting (ADR&nbsp;0016 FO-1) — the desktop counterpart to the web kit's
 * {@code WorkspaceUsage}. Produced by {@link WorkspaceView#usage()}; {@code pendingOperations} is a live count only for
 * an {@code open} project (a peek does not materialize a closed one).
 *
 * @param localName          the workspace label
 * @param projectId          the server project id
 * @param state              the lifecycle state (LOCAL / SHARED / CHECKED_OUT)
 * @param open               whether the project space is currently materialized
 * @param pendingOperations  the uncommitted local operation count (0 for a closed project — open it for a live count)
 */
public record WorkspaceUsage(
        String localName,
        String projectId,
        ProjectState state,
        boolean open,
        int pendingOperations) {
}
