package com.humanfactor.emf.repository.clientkit.net;

import com.humanfactor.emf.repository.clientkit.net.ConnectionStatus.Severity;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The per-project sync-status derivation (ADR&nbsp;0006, Phase&nbsp;2): the pure projection from pending state,
 * connectivity, and the transient sync/conflict signals to the one badge a project row shows — with the precedence
 * that a conflict beats an in-flight sync beats pending-while-offline beats pending.
 */
class ProjectSyncStatusTest {

    @Test
    void cleanProjectIsSynced() {
        assertSame(ProjectSyncStatus.SYNCED,
                ProjectSyncStatus.of(false, false, false, Connectivity.ONLINE));
        assertTrue(ProjectSyncStatus.SYNCED.isSynced(), "SYNCED is the quiet default");
    }

    @Test
    void pendingChangesAreModifiedWhenOnline_offlineWhenUnreachable() {
        assertSame(ProjectSyncStatus.DIRTY,
                ProjectSyncStatus.of(true, false, false, Connectivity.ONLINE));
        assertSame(ProjectSyncStatus.OFFLINE,
                ProjectSyncStatus.of(true, false, false, Connectivity.OFFLINE));
    }

    @Test
    void aCleanProjectStaysSyncedEvenWhenOffline() {
        // Nothing pending → nothing stuck → not "offline" as a sync status, even if the network is down.
        assertSame(ProjectSyncStatus.SYNCED,
                ProjectSyncStatus.of(false, false, false, Connectivity.OFFLINE));
    }

    @Test
    void syncingAndConflictTakePrecedence() {
        assertSame(ProjectSyncStatus.SYNCING,
                ProjectSyncStatus.of(true, false, true, Connectivity.ONLINE));
        assertSame(ProjectSyncStatus.CONFLICTED,
                ProjectSyncStatus.of(true, true, true, Connectivity.OFFLINE),
                "a conflict outranks syncing and offline");
    }

    @Test
    void aNullMonitorIsTreatedAsOnline() {
        assertSame(ProjectSyncStatus.DIRTY, ProjectSyncStatus.of(true, false, false, null));
    }

    @Test
    void labelsAndSeverities() {
        assertSame(Severity.OK, ProjectSyncStatus.SYNCED.severity());
        assertSame(Severity.ERROR, ProjectSyncStatus.CONFLICTED.severity());
        assertSame(Severity.WARN, ProjectSyncStatus.OFFLINE.severity());
        assertFalse(ProjectSyncStatus.DIRTY.isSynced());
        assertSame("Offline", ProjectSyncStatus.OFFLINE.label());
    }
}
