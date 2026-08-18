package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.realtime.ConflictResolution;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;

/**
 * The workbench binding of the SDK's {@link ConflictResolution} seam: it applies a project's policy through the RCP
 * {@link ConflictPolicyService} (which owns the per-project {@code ConflictPolicy} store, the feature joins, and the
 * merge audit trail). Shared by the realtime {@code AutoUpdateManager} and the sync {@code OutboxPusher} bindings so
 * both resolve conflicts by exactly the same policy (ADR&nbsp;0011 phase 2).
 */
public final class WorkbenchConflictResolution implements ConflictResolution {

    @Override
    public boolean isAutomatic(String projectId) {
        return ConflictPolicyService.get().policyFor(projectId).isAutomatic();
    }

    @Override
    public boolean resolve(String projectId, SyncGateway sync, String fromVersion) {
        return ConflictPolicyService.get().resolve(sync, projectId, fromVersion).isResolved();
    }
}
