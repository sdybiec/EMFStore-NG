package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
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

    /** A SyncGateway whose update() returns a scripted result and counts calls. */
    private static final class FakeGateway implements SyncGateway {
        private final UpdateResult updateResult;
        int updateCalls;

        FakeGateway(UpdateResult updateResult) {
            this.updateResult = updateResult;
        }

        @Override public List<AbstractOperation> pendingCanonized() {
            return List.of();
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
