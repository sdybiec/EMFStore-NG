package com.humanfactor.emf.repository.admin.retention;

import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reference {@link ArchiveSink} that keeps archived versions in memory, keyed by project and version id — the
 * in-memory implementation of the cold-storage seam, for tests and small deployments. A production deployer
 * supplies an object-storage or WORM-bucket sink instead.
 */
public final class InMemoryArchiveSink implements ArchiveSink {

    private final Map<String, Map<VersionId, Version>> archived = new LinkedHashMap<>();

    @Override
    public synchronized void archive(String projectId, Version version) {
        archived.computeIfAbsent(projectId, k -> new LinkedHashMap<>()).put(version.id(), version);
    }

    /** The versions archived for a project (empty if none). */
    public synchronized List<Version> archivedFor(String projectId) {
        Map<VersionId, Version> byId = archived.get(projectId);
        return byId == null ? List.of() : new ArrayList<>(byId.values());
    }

    /** Whether a specific version was archived. */
    public synchronized boolean contains(String projectId, VersionId id) {
        Map<VersionId, Version> byId = archived.get(projectId);
        return byId != null && byId.containsKey(id);
    }
}
