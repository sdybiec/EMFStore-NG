package com.humanfactor.emf.repository.clientkit.realtime;

/**
 * The sink an {@link AutoUpdateManager} flags a project's conflict state on (ADR&nbsp;0011), behind a toolkit-free
 * seam so the manager need not reach the sync engine or a host singleton directly. A host binds it to its
 * {@code SyncEngine}'s {@code markConflicted}/{@code clearConflicted} (which drive the project's status badge); a
 * headless embedder can supply {@link #none()}.
 */
public interface ConflictStatus {

    void markConflicted(String projectId);

    void clearConflicted(String projectId);

    /** A no-op sink for an embedder that does not surface per-project conflict badges. */
    static ConflictStatus none() {
        return new ConflictStatus() {
            @Override public void markConflicted(String projectId) {
            }
            @Override public void clearConflicted(String projectId) {
            }
        };
    }
}
