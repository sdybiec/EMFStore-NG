package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.clientkit.sync.TestOps.composite;
import static com.humanfactor.emf.repository.clientkit.sync.TestOps.leaf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link CommitViewModel} preview, counts, gating, and MRU recording (drill-down §3, §5). */
class CommitViewModelTest {

    private static final Instant WHEN = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void previewShowsPayloadAndCounts() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.pending = List.of(leaf("a"), composite(leaf("b"), leaf("c")));
        CommitViewModel vm = new CommitViewModel("Clients", gateway);

        CommitPreview preview = vm.preview();

        assertEquals("Clients", preview.projectId());
        assertEquals(2, preview.compositeCount());
        assertEquals(3, preview.overallCount());
        assertFalse(preview.isEmpty());
        assertTrue(vm.canCommit());
    }

    @Test
    void emptyPendingDisablesCommit() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.pending = List.of();
        CommitViewModel vm = new CommitViewModel("Clients", gateway);
        assertFalse(vm.canCommit());
        assertTrue(vm.preview().isEmpty());
    }

    @Test
    void committedRecordsTheMessage() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.pending = List.of(leaf("a"));
        gateway.commitResult = new CommitResult(CommitResult.Status.COMMITTED, VersionId.of("v2"));
        CommitViewModel vm = new CommitViewModel("Clients", gateway);

        CommitResult result = vm.commit("alice", "initial import", WHEN);

        assertTrue(result.isCommitted());
        assertEquals("alice", gateway.committedLog.author());
        assertEquals("initial import", gateway.committedLog.message());
        assertEquals(WHEN, gateway.committedLog.timestamp());
        assertEquals(List.of("initial import"), vm.previousMessages());
    }

    @Test
    void rejectedDoesNotRecordTheMessage() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.pending = List.of(leaf("a"));
        gateway.commitResult = new CommitResult(CommitResult.Status.REJECTED, null);
        CommitViewModel vm = new CommitViewModel("Clients", gateway);

        CommitResult result = vm.commit("alice", "will be rejected", WHEN);

        assertTrue(result.isRejected());
        assertEquals(List.of(), vm.previousMessages());
    }

    @Test
    void syncedRecordsTheMessage() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.pending = List.of(leaf("a"));
        gateway.syncResult = new SyncResult(SyncResult.Status.SYNCED, VersionId.of("v3"));
        CommitViewModel vm = new CommitViewModel("Clients", gateway);

        SyncResult result = vm.sync("alice", "atomic sync", WHEN);

        assertFalse(result.isConflict());
        assertEquals("alice", gateway.syncedLog.author());
        assertEquals("atomic sync", gateway.syncedLog.message());
        assertEquals(WHEN, gateway.syncedLog.timestamp());
        assertEquals(List.of("atomic sync"), vm.previousMessages());
    }

    @Test
    void syncConflictDoesNotRecordTheMessage() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.pending = List.of(leaf("a"));
        gateway.syncResult = new SyncResult(SyncResult.Status.CONFLICT, VersionId.of("v9"));
        CommitViewModel vm = new CommitViewModel("Clients", gateway);

        SyncResult result = vm.sync("alice", "loses the race", WHEN);

        assertTrue(result.isConflict());
        assertEquals(List.of(), vm.previousMessages());
    }
}
