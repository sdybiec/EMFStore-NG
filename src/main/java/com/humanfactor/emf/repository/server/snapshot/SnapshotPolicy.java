package com.humanfactor.emf.repository.server.snapshot;

import com.humanfactor.emf.repository.server.VersioningEngine;

/**
 * Decides how often the {@link VersioningEngine} captures a full-state snapshot for a project — the space/time
 * knob behind {@code resolve} (more snapshots ⇒ faster resolve, more storage). The engine consults
 * {@link #intervalFor} on every commit, so a per-project override can replace the one global default.
 *
 * <p>Changing an interval affects only <b>future</b> commits; existing snapshots are untouched, and
 * {@code resolve} works regardless of where snapshots happen to fall — so the cadence is a performance/storage
 * setting, never a correctness one.
 */
public interface SnapshotPolicy {

    /** The effective snapshot interval for a project (always {@code >= 1}). */
    int intervalFor(String projectId);

    /** A policy with one fixed interval for every project (the historical behavior). */
    static SnapshotPolicy fixed(int interval) {
        int i = Math.max(1, interval);
        return projectId -> i;
    }
}
