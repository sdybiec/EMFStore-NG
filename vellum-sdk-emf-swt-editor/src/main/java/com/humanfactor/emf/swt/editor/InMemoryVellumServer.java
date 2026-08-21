package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A shared, in-process stand-in for a Vellum server that several {@link InMemoryVellumConnection}s can point at — just
 * enough to demonstrate the multi-client incoming-update path (one client commits, another pulls those operations)
 * with no network. Per project it holds the v0 baseline (for a checkout) and the ordered list of committed change
 * packages; version <em>n</em> is the ops in {@code versions[n-1]}. It is deliberately not the real versioned store —
 * no branching, no conflict detection — but it is enough to drive Share &rarr; Commit on one client and Update on
 * another through the exact same {@link VellumConnection} seam a real server would sit behind.
 */
public final class InMemoryVellumServer {

    private record ServerProject(Project baseline, List<List<AbstractOperation>> versions) { }

    private final Map<String, ServerProject> projects = new ConcurrentHashMap<>();

    public synchronized boolean isShared(String projectId) {
        return projects.containsKey(projectId);
    }

    /** Register a project at v0 with a copy of its baseline. Idempotent. */
    public synchronized void share(String projectId, Project baseline) {
        projects.putIfAbsent(projectId, new ServerProject(baseline.copy(), new ArrayList<>()));
    }

    /** A fresh copy of the project's v0 baseline (for a checkout), or {@code null} if it is not shared. */
    public synchronized Project baseline(String projectId) {
        ServerProject project = projects.get(projectId);
        return project == null ? null : project.baseline().copy();
    }

    /** Append a commit and return the new head version, or 0 if the project is not shared. */
    public synchronized int commit(String projectId, List<AbstractOperation> operations) {
        ServerProject project = projects.get(projectId);
        if (project == null) {
            return 0;
        }
        project.versions().add(List.copyOf(operations));
        return project.versions().size();
    }

    /** The current head version (0 if nothing committed). */
    public synchronized int head(String projectId) {
        ServerProject project = projects.get(projectId);
        return project == null ? 0 : project.versions().size();
    }

    /** All operations committed after {@code fromVersion}, oldest first (empty if the caller is at head). */
    public synchronized List<AbstractOperation> changesSince(String projectId, int fromVersion) {
        ServerProject project = projects.get(projectId);
        List<AbstractOperation> out = new ArrayList<>();
        if (project != null) {
            for (int version = fromVersion; version < project.versions().size(); version++) {
                out.addAll(project.versions().get(version));
            }
        }
        return out;
    }
}
