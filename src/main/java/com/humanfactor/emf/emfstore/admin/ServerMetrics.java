package com.humanfactor.emf.emfstore.admin;

import java.util.Map;

/** A point-in-time server health/metrics snapshot (spec §13.3). */
public record ServerMetrics(int projectCount, int totalVersions, Map<String, Integer> versionsByProject) {

    public ServerMetrics {
        versionsByProject = Map.copyOf(versionsByProject);
    }
}
