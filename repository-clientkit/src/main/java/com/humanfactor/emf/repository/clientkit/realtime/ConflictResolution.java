package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;

/**
 * The per-project conflict-resolution policy, behind a toolkit-free seam (ADR&nbsp;0006 Phase&nbsp;4; ADR&nbsp;0011).
 * The realtime {@link AutoUpdateManager} and the sync {@code OutboxPusher} apply a project's policy to a conflicted
 * sync through this seam instead of reaching a host singleton: {@link #isAutomatic} gates whether the project resolves
 * without asking, and {@link #resolve} applies the policy and reports whether it landed. A host binds it over its
 * conflict-policy store + merge machinery; a headless embedder can supply {@link #manual()} (never resolves).
 */
public interface ConflictResolution {

    /** Whether {@code projectId} resolves conflicts automatically (vs. asking the user). */
    boolean isAutomatic(String projectId);

    /**
     * Apply {@code projectId}'s policy to a conflict on {@code sync} whose local base is {@code fromVersion}
     * (for the merge audit range). Returns {@code true} when the merge resolved and was applied, {@code false} when
     * the policy declined or the merge aborted.
     */
    boolean resolve(String projectId, SyncGateway sync, String fromVersion);

    /** A seam that never resolves automatically — every conflict falls back to the interactive path (the ASK default). */
    static ConflictResolution manual() {
        return new ConflictResolution() {
            @Override public boolean isAutomatic(String projectId) {
                return false;
            }
            @Override public boolean resolve(String projectId, SyncGateway sync, String fromVersion) {
                return false;
            }
        };
    }
}
