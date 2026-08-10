package com.humanfactor.emf.repository.clientkit;

import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;

/**
 * Lifecycle of a workspace project as the workbench presents it (drill-down
 * {@code vellum-rcp-share-checkout.md} §1, {@code vellum-rcp-scaffolding-and-shell.md} §6).
 *
 * <ul>
 *   <li>{@link #LOCAL} — created in the workspace, never shared; no origin server.</li>
 *   <li>{@link #SHARED} — a local project promoted to a server (M4 Share); the sharer owns it.</li>
 *   <li>{@link #CHECKED_OUT} — materialized from a server the workbench did not itself create.</li>
 * </ul>
 *
 * <p>The SDK's {@link ProjectSpaceHandle} does not record the shared-vs-checked-out distinction, so the
 * workbench tracks it here: {@link #forHandle} derives a safe default from the handle's origin, and the
 * share/checkout milestones (M4) set the precise state as they perform the transition.
 */
public enum ProjectState {

    LOCAL,
    SHARED,
    CHECKED_OUT;

    /**
     * Best-effort state for a restored handle: no origin server means the project is workspace-only
     * ({@link #LOCAL}); an origin means it came from a server ({@link #CHECKED_OUT} by default). A project
     * the workbench shared in this session is marked {@link #SHARED} explicitly by the share flow.
     */
    public static ProjectState forHandle(ProjectSpaceHandle handle) {
        return handle.origin() == null ? LOCAL : CHECKED_OUT;
    }

    /** True when the project exists on a server (shared or checked out), so history/commit apply. */
    public boolean isOnServer() {
        return this != LOCAL;
    }
}
