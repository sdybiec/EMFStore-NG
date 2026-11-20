package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.PendingUpdate;
import com.humanfactor.emf.repository.client.StaleUpdateException;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of {@link AutoUpdater} (spec: real-time updates): a remote commit to the watched
 * project/branch triggers an update and reports the outcome; other projects/branches are ignored; a conflict is
 * reported (not silently merged); closing stops updates.
 */
class AutoUpdaterTest {

    private static VersionEvent commit(String projectId, String branch, String version) {
        return new VersionEvent(projectId, branch, VersionId.of(version));
    }

    @Test
    void remoteCommitTriggersUpdateAndNotifies() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();
        List<AutoUpdateEvent> events = new ArrayList<>();

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier)) {
            updater.addListener(events::add);
            updater.start();
            notifier.emit(commit("P", "trunk", "v2"));
        }

        assertEquals(1, gateway.updateCalls);
        assertEquals(1, events.size());
        assertTrue(events.get(0).wasApplied());
        assertEquals(VersionId.of("v2"), events.get(0).result().version());
    }

    @Test
    void ignoresOtherProjectsAndBranches() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier).start()) {
            notifier.emit(commit("OTHER", "trunk", "v2")); // different project
            notifier.emit(commit("P", "feature", "v2"));   // different branch
        }

        assertEquals(0, gateway.updateCalls, "no update for other projects/branches");
    }

    @Test
    void conflictIsReportedNotSilentlyMerged() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.CONFLICT, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();
        List<AutoUpdateEvent> events = new ArrayList<>();

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier)) {
            updater.addListener(events::add);
            updater.start();
            notifier.emit(commit("P", "trunk", "v2"));
        }

        assertTrue(events.get(0).isConflict(), "a conflict is surfaced for the Merge Wizard");
        assertFalse(events.get(0).wasApplied());
    }

    @Test
    void closeStopsFurtherUpdates() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();

        AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier).start();
        updater.close();
        notifier.emit(commit("P", "trunk", "v2"));

        assertEquals(0, gateway.updateCalls, "no updates after close");
    }

    @Test
    void anyBranchWhenBranchIsNull() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();

        try (AutoUpdater updater = new AutoUpdater("P", null, gateway, notifier).start()) {
            notifier.emit(commit("P", "feature", "v2"));
        }

        assertEquals(1, gateway.updateCalls, "a null branch watches every branch");
    }

    @Test
    void updateRunsThroughTheGuard() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();
        int[] guarded = {0};
        UpdateGuard guard = update -> {
            guarded[0]++;
            return update.get();
        };

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier, guard).start()) {
            notifier.emit(commit("P", "trunk", "v2"));
        }

        assertEquals(1, guarded[0], "the update ran through the guard (recorder-suspension hook)");
        assertEquals(1, gateway.updateCalls);
    }

    /**
     * A commit's own announcement arrives while the commit is still in flight, and the update it triggered used to run
     * then: in the workbench it fetched against the old base on the UI thread, the commit's worker moved the base
     * meanwhile, and the apply refused with "the workspace moved from v0 to v1 between fetching this update and
     * applying it", logged as an unhandled event-loop exception. With a slower answer the refusal would not even have
     * fired: the update would have brought the user's own commit back as an incoming change. So while a local sync is
     * in flight the update is held, under every admission policy, and runs once the sync is over.
     */
    @Test
    void anUpdateIsHeldWhileALocalSyncIsInFlightThenRuns() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();
        List<AutoUpdateEvent> events = new ArrayList<>();
        boolean[] syncing = {true};

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier)
                .whileSyncing(() -> syncing[0])) {
            updater.addListener(events::add);
            updater.start();

            notifier.emit(commit("P", "trunk", "v2"));
            assertEquals(0, gateway.updateCalls, "an update ran while the project's own sync was in flight");
            assertTrue(updater.hasDeferredUpdate());
            assertTrue(events.get(0).isDeferred());

            syncing[0] = false;
            updater.retryDeferred();
            assertEquals(1, gateway.updateCalls, "the held update did not run once the sync was over");
            assertFalse(updater.hasDeferredUpdate());
        }
    }

    /**
     * The check is made again where the update runs, because the workbench's guard marshals onto the UI thread and a
     * commit can start there between the check on the notifier's thread and the update.
     */
    @Test
    void aSyncThatStartsWhileTheUpdateWaitsForTheGuardStillHoldsIt() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();
        boolean[] syncing = {false};
        UpdateGuard guard = update -> {
            syncing[0] = true; // the user pressed Commit while the update was queued for the UI thread
            return update.get();
        };

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier, guard)
                .whileSyncing(() -> syncing[0]).start()) {
            notifier.emit(commit("P", "trunk", "v2"));

            assertEquals(0, gateway.updateCalls, "the update ran inside a sync that began after the first check");
            assertTrue(updater.hasDeferredUpdate());
        }
    }

    /**
     * The guard gets the apply and not the fetch. The workbench's guard is the display thread, and handing it the
     * whole update made every automatic update's server round trip there.
     */
    @Test
    void theFetchStaysOnTheCallingThreadAndOnlyTheApplyGoesThroughTheGuard() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        gateway.splits = true;
        FakeNotifier notifier = new FakeNotifier();
        int[] fetchesInsideTheGuard = {0};
        UpdateGuard guard = update -> {
            int before = gateway.fetchCalls;
            UpdateResult result = update.get();
            fetchesInsideTheGuard[0] += gateway.fetchCalls - before;
            return result;
        };

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier, guard).start()) {
            notifier.emit(commit("P", "trunk", "v2"));
        }

        assertEquals(1, gateway.fetchCalls);
        assertEquals(0, fetchesInsideTheGuard[0], "the fetch ran inside the guard, which is the display thread");
        assertEquals(1, gateway.updateCalls, "the apply did not run");
    }

    /** A commit that starts and ends between the fetch and the apply moves the base; the answer is to fetch again. */
    @Test
    void aFetchTheBaseOutranIsFetchedAgainAndApplied() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        gateway.splits = true;
        gateway.staleApplies = 1;
        FakeNotifier notifier = new FakeNotifier();
        List<AutoUpdateEvent> events = new ArrayList<>();

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier)) {
            updater.addListener(events::add);
            updater.start();
            notifier.emit(commit("P", "trunk", "v2"));
        }

        assertEquals(2, gateway.fetchCalls, "a stale fetch was not fetched again");
        assertTrue(events.get(0).wasApplied());
    }

    /** Bounded: a base that keeps moving holds the update for the next retry rather than fetching forever. */
    @Test
    void aBaseThatKeepsMovingHoldsTheUpdate() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        gateway.splits = true;
        gateway.staleApplies = AutoUpdater.FETCHES;
        FakeNotifier notifier = new FakeNotifier();

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier).start()) {
            notifier.emit(commit("P", "trunk", "v2"));

            assertEquals(AutoUpdater.FETCHES, gateway.fetchCalls);
            assertEquals(0, gateway.updateCalls);
            assertTrue(updater.hasDeferredUpdate(), "the update was dropped rather than held");
        }
    }

    @Test
    void deferWhileDirtyHoldsTheUpdateUntilCleanThenReattempts() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        gateway.pending = List.of(dirtyOp()); // local edits in flight
        FakeNotifier notifier = new FakeNotifier();
        List<AutoUpdateEvent> events = new ArrayList<>();

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier)
                .withAdmission(new DeferWhileDirtyGuard(), EditActivity.NONE)) {
            updater.addListener(events::add);
            updater.start();

            notifier.emit(commit("P", "trunk", "v2"));
            assertEquals(0, gateway.updateCalls, "dirty → nothing applied");
            assertTrue(updater.hasDeferredUpdate());
            assertTrue(events.get(0).isDeferred());
            assertFalse(events.get(0).wasApplied());
            assertFalse(events.get(0).isConflict());

            gateway.pending = List.of();  // the user commits/reverts → clean
            updater.retryDeferred();
            assertEquals(1, gateway.updateCalls, "the gate opened → the deferred update applied");
            assertFalse(updater.hasDeferredUpdate());
            assertTrue(events.get(1).wasApplied());
        }
    }

    @Test
    void retryDeferredIsANoOpWhenNothingIsDeferred() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier)
                .withAdmission(new DeferWhileDirtyGuard(), EditActivity.NONE).start()) {
            updater.retryDeferred();
            assertEquals(0, gateway.updateCalls);
            assertFalse(updater.hasDeferredUpdate());
        }
    }

    @Test
    void idleOnlyDefersWhileTypingThenAppliesOnceIdle() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v2")));
        FakeNotifier notifier = new FakeNotifier();
        FakeActivity activity = new FakeActivity();
        activity.millisSinceLastEdit = 100; // just typed

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier)
                .withAdmission(new IdleOnlyGuard(500), activity).start()) {
            notifier.emit(commit("P", "trunk", "v2"));
            assertEquals(0, gateway.updateCalls, "still typing → deferred");
            assertTrue(updater.hasDeferredUpdate());

            activity.millisSinceLastEdit = 800; // the editor went idle
            updater.retryDeferred();
            assertEquals(1, gateway.updateCalls, "idle long enough → applied");
        }
    }

    @Test
    void aBurstOfDeferredCommitsCollapsesToOneCatchUp() {
        FakeGateway gateway = new FakeGateway(new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v4")));
        gateway.pending = List.of(dirtyOp());
        FakeNotifier notifier = new FakeNotifier();

        try (AutoUpdater updater = new AutoUpdater("P", "trunk", gateway, notifier)
                .withAdmission(new DeferWhileDirtyGuard(), EditActivity.NONE).start()) {
            notifier.emit(commit("P", "trunk", "v2"));
            notifier.emit(commit("P", "trunk", "v3"));
            notifier.emit(commit("P", "trunk", "v4"));
            assertEquals(0, gateway.updateCalls);

            gateway.pending = List.of();
            updater.retryDeferred();
            assertEquals(1, gateway.updateCalls, "three deferred commits collapse to one catch-up update");
        }
    }

    private static AbstractOperation dirtyOp() {
        return new AbstractOperation() {
            @Override public void apply(com.humanfactor.emf.repository.model.Project project) { }
            @Override public AbstractOperation reverse() { return this; }
            @Override public com.humanfactor.emf.repository.model.ModelElementId modelElementId() {
                return com.humanfactor.emf.repository.model.ModelElementId.fromString("elem-1");
            }
        };
    }

    /** An EditActivity whose composite/idle signals the test drives. */
    private static final class FakeActivity implements EditActivity {
        boolean compositeOpen;
        long millisSinceLastEdit = Long.MAX_VALUE;

        @Override public boolean compositeOpen() {
            return compositeOpen;
        }

        @Override public long millisSinceLastEdit() {
            return millisSinceLastEdit;
        }
    }

    /** A notifier that hands the watcher an emit hook and honors close(). */
    private static final class FakeNotifier implements RemoteCommitNotifier {
        private Consumer<VersionEvent> consumer;
        private boolean active;

        @Override
        public AutoCloseable watch(String projectId, Consumer<VersionEvent> onCommit) {
            this.consumer = onCommit;
            this.active = true;
            return () -> active = false;
        }

        void emit(VersionEvent event) {
            if (active && consumer != null) {
                consumer.accept(event);
            }
        }
    }

    /** A SyncGateway whose update() returns a scripted result and counts calls; {@code pending} drives dirtiness. */
    private static final class FakeGateway implements SyncGateway {
        private final UpdateResult updateResult;
        int updateCalls;
        List<AbstractOperation> pending = List.of(); // non-empty ⇒ the local model is dirty
        boolean splits;   // whether it offers fetchUpdate/applyUpdate, as ControllerSyncGateway does
        int fetchCalls;
        int staleApplies; // how many applies to refuse as fetched against a base that has since moved

        FakeGateway(UpdateResult updateResult) {
            this.updateResult = updateResult;
        }

        @Override public List<AbstractOperation> pendingCanonized() {
            return pending;
        }

        @Override public CommitResult commit(LogMessage log) {
            throw new UnsupportedOperationException("not used");
        }

        @Override public UpdatePreview previewUpdate() {
            throw new UnsupportedOperationException("not used");
        }

        @Override public UpdateResult update() {
            updateCalls++;
            return updateResult;
        }

        @Override public PendingUpdate fetchUpdate() {
            if (!splits) {
                return SyncGateway.super.fetchUpdate();
            }
            fetchCalls++;
            return new PendingUpdate(null, VersionId.of("v1"));
        }

        @Override public UpdateResult applyUpdate(PendingUpdate fetched, ProgressSink progress) {
            if (staleApplies > 0) {
                staleApplies--;
                throw new StaleUpdateException("the workspace moved between fetching this update and applying it");
            }
            updateCalls++;
            return updateResult;
        }

        @Override public com.humanfactor.emf.repository.client.SyncResults.SyncResult sync(LogMessage log) {
            throw new UnsupportedOperationException("not used");
        }

        @Override public com.humanfactor.emf.repository.client.workspace.ConflictInbox conflicts() {
            return new com.humanfactor.emf.repository.client.workspace.ConflictInbox(List.of(), List.of());
        }

        @Override public UpdateResult resolveWith(
                com.humanfactor.emf.repository.merge.InteractiveMergePolicy.MergeChoicePrompt prompt) {
            throw new UnsupportedOperationException("not used");
        }
    }
}
