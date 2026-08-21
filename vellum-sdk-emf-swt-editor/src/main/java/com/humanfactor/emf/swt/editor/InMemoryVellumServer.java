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
 *
 * <p>It also holds a per-project <b>exclusive lock</b> — the minimum needed to demonstrate the pessimistic
 * {@link VellumConnection#sync} verb (spec §7.3): while one client holds a project's lock, a competing writer's commit
 * is rejected, so a locked update-then-commit cannot be interleaved. This mirrors the real server's
 * {@code acquireLock}/{@code releaseLock} and the sync-lock check on commit.
 */
public final class InMemoryVellumServer {

    private record ServerProject(Project baseline, List<List<AbstractOperation>> versions) { }

    private final Map<String, ServerProject> projects = new ConcurrentHashMap<>();
    private final Map<String, String> locks = new ConcurrentHashMap<>(); // projectId → holder clientId

    public synchronized boolean isShared(String projectId) {
        return projects.containsKey(projectId);
    }

    /**
     * Acquire the project's exclusive lock for {@code clientId} (spec §7.3). Returns a lock token (the holder id) —
     * reentrant for the same client — or {@code null} if another client already holds it.
     */
    public synchronized String acquireLock(String projectId, String clientId) {
        String holder = locks.get(projectId);
        if (holder != null && !holder.equals(clientId)) {
            return null; // held by another client
        }
        locks.put(projectId, clientId);
        return clientId;
    }

    /** Release the project's lock if {@code token} holds it. */
    public synchronized void releaseLock(String projectId, String token) {
        if (token != null) {
            locks.remove(projectId, token);
        }
    }

    /** The client currently holding the project's lock, or {@code null} if it is free. */
    public synchronized String lockHolder(String projectId) {
        return locks.get(projectId);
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

    /**
     * Append a commit for {@code clientId} and return the new head version. Returns {@code 0} if the project is not
     * shared, or {@code -1} if another client holds the project's sync lock (a competing writer blocked, spec §7.3).
     * A client committing under its own held lock (the pessimistic {@code sync} path) is allowed.
     */
    public synchronized int commit(String projectId, List<AbstractOperation> operations, String clientId) {
        ServerProject project = projects.get(projectId);
        if (project == null) {
            return 0;
        }
        String holder = locks.get(projectId);
        if (holder != null && !holder.equals(clientId)) {
            return -1; // the project is sync-locked by another client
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
