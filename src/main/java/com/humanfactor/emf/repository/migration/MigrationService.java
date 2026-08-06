package com.humanfactor.emf.repository.migration;

import com.humanfactor.emf.repository.admin.health.MaintenanceMode;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

/**
 * Runs metamodel migration under maintenance mode (spec §13.4): resolves the branch head,
 * applies the {@link MigrationStrategy}, and re-baselines — writing a fresh snapshot in
 * the migrated form while older history is retained read-only.
 */
public final class MigrationService {

    private final VersioningEngine engine;
    private final MaintenanceMode maintenance;

    public MigrationService(VersioningEngine engine, MaintenanceMode maintenance) {
        this.engine = engine;
        this.maintenance = maintenance;
    }

    public Version migrate(String projectId, String branchName, MigrationStrategy strategy, LogMessage log) {
        if (!maintenance.isInMaintenance(projectId)) {
            throw new IllegalStateException("migration requires the project to be in maintenance mode");
        }
        Branch branch = engine.requireBranch(projectId, branchName);
        Project head = engine.resolve(projectId, branch.head());
        Project migrated = strategy.migrate(head);
        return engine.reBaseline(projectId, branchName, migrated, log);
    }
}
