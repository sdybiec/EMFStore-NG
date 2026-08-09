package com.humanfactor.emf.repository.admin.health;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks which projects are quiesced for maintenance (spec §13.3, §13.4). Destructive
 * or migration operations require the project to be in maintenance mode.
 */
public final class MaintenanceMode {

    private final Set<String> inMaintenance = ConcurrentHashMap.newKeySet();

    public void enter(String projectId) {
        inMaintenance.add(projectId);
    }

    public void exit(String projectId) {
        inMaintenance.remove(projectId);
    }

    public boolean isInMaintenance(String projectId) {
        return inMaintenance.contains(projectId);
    }
}
