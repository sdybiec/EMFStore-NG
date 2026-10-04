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
 *
 * <h2>A version count is the wrong unit, and the measurement says why (ADR 0017 §5.4)</h2>
 *
 * An interval counts <em>commits</em>, which says nothing about how much work is between them. A reported import
 * made commits of 42,226 operations each; an ordinary edit is two. Under a fixed interval of 100 both count as
 * one, so the interval decided how often a snapshot happened and not how much it cost — and the cost is the whole
 * problem: a snapshot whose replay window contains a bulk import holds <b>every element that import created</b>
 * (measured: 23,615 of 23,614), while one taken after a window of ordinary editing holds 0.84% of the project.
 *
 * <p>So {@link #operationBoundFor} is the second lever, and it is the one that bounds the cost. Operations are an
 * <b>upper bound on the elements</b> a window can touch — measured at 0.559 elements per operation on an import
 * and 1.000 on a bulk edit, never above one, because an operation names at least one element and usually shares
 * it — so bounding operations bounds what a lazy project would have to hold.
 *
 * <p><b>It also inverts the obvious tuning.</b> While a snapshot cost the whole project, making snapshots rare
 * was the only lever worth pulling, and the embedder raised its interval from 5 to 100 for exactly that reason.
 * Once a snapshot costs the overlay instead, rare is what lets the overlay grow: cheap snapshots taken often are
 * what keep it small.
 */
public interface SnapshotPolicy {

    /** The effective snapshot interval for a project (always {@code >= 1}). */
    int intervalFor(String projectId);

    /**
     * How many operations may accumulate since this project's last snapshot before the next commit takes one.
     *
     * <p>{@link Integer#MAX_VALUE} — the default — means no bound, which is the behaviour every policy had before
     * this existed. A bound is an <em>additional</em> reason to snapshot, never a reason not to: the interval and
     * the branch point still apply, so turning it on can only make snapshots more frequent.
     *
     * <p>The count is kept in memory by the engine and resets when a snapshot is stored, so a restart re-arms it
     * from zero and the first snapshot after a restart can fall later than it otherwise would. That is a cadence
     * property and this interface already says cadence is never a correctness one — the interval remains the
     * backstop. Deriving the count from storage instead would mean walking back to the last snapshot, which is
     * the walk the whole design is trying not to pay.
     */
    default int operationBoundFor(String projectId) {
        return Integer.MAX_VALUE;
    }

    /** A policy with one fixed interval for every project and no operation bound (the historical behavior). */
    static SnapshotPolicy fixed(int interval) {
        int i = Math.max(1, interval);
        return projectId -> i;
    }

    /**
     * One fixed interval and one fixed operation bound for every project.
     *
     * <p>The pairing is the point: the interval bounds how far a resolve has to replay, and the bound caps what
     * any one snapshot has to hold. Neither alone does both.
     */
    static SnapshotPolicy bounded(int interval, int operations) {
        int i = Math.max(1, interval);
        int ops = Math.max(1, operations);
        return new SnapshotPolicy() {

            @Override
            public int intervalFor(String projectId) {
                return i;
            }

            @Override
            public int operationBoundFor(String projectId) {
                return ops;
            }
        };
    }
}
