package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import com.humanfactor.emf.repository.clientkit.net.ProjectSyncStatus;
import com.humanfactor.emf.repository.clientkit.sync.SyncEngine.PushOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The offline-first sync coordinator (ADR&nbsp;0006, Phase&nbsp;3): the outbox that queues a commit the user made
 * offline and drains it on reconnect (idempotently, never inventing commits), and the per-project sync-status signals
 * (syncing / conflicted) the Model Explorer badges render. Driven by a real {@link ConnectivityMonitor} over a fake
 * probe, a synchronous drain executor, and a recording {@link SyncEngine.Pusher}.
 */
class SyncEngineTest {

    private static final Executor SYNC = Runnable::run; // deterministic: drains inline

    /** A pusher that records its calls and returns a configurable outcome, with a hook to run before returning. */
    private static final class RecordingPusher implements SyncEngine.Pusher {
        final List<String> pushed = new ArrayList<>();
        PushOutcome outcome = PushOutcome.PUSHED;
        Runnable beforeReturn;

        @Override
        public PushOutcome push(String projectId, String message) {
            pushed.add(projectId + ":" + message);
            if (beforeReturn != null) {
                beforeReturn.run();
            }
            return outcome;
        }
    }

    @Test
    void requestPushWhileOnlineDrainsImmediately() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        RecordingPusher pusher = new RecordingPusher();
        SyncEngine engine = new SyncEngine(monitor, pusher, SYNC);

        engine.requestPush("P", "my commit");

        assertEquals(List.of("P:my commit"), pusher.pushed, "an online push is attempted at once");
        assertFalse(engine.isQueued("P"), "a landed commit leaves the outbox");
        assertSame(ProjectSyncStatus.SYNCED, engine.status("P", false));
    }

    @Test
    void aCommitMadeOfflineIsQueuedAndDrainsOnReconnect() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        RecordingPusher pusher = new RecordingPusher();
        SyncEngine engine = new SyncEngine(monitor, pusher, SYNC);

        monitor.reportUnreachable(); // the server goes away
        engine.requestPush("P", "offline edit");
        assertTrue(engine.isQueued("P"), "offline, the intent is queued, not lost");
        assertTrue(pusher.pushed.isEmpty(), "nothing is pushed while offline");
        assertSame(ProjectSyncStatus.OFFLINE, engine.status("P", true), "pending + offline shows OFFLINE");

        monitor.reportReachable(); // reconnect
        assertEquals(List.of("P:offline edit"), pusher.pushed, "the reconnect drains the outbox");
        assertFalse(engine.isQueued("P"));
    }

    @Test
    void aFailedPushStaysQueuedAndRetriesOnTheNextDrain() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        RecordingPusher pusher = new RecordingPusher();
        pusher.outcome = PushOutcome.FAILED;
        SyncEngine engine = new SyncEngine(monitor, pusher, SYNC);

        engine.requestPush("P", "msg");
        assertTrue(engine.isQueued("P"), "a push that could not reach the server stays queued");

        pusher.outcome = PushOutcome.PUSHED;
        engine.drainOutbox();
        assertEquals(List.of("P:msg", "P:msg"), pusher.pushed, "retried on the next drain");
        assertFalse(engine.isQueued("P"));
    }

    @Test
    void aRejectedOrConflictingPushLeavesTheQueueAndMarksConflicted() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        RecordingPusher pusher = new RecordingPusher();
        pusher.outcome = PushOutcome.CONFLICT;
        SyncEngine engine = new SyncEngine(monitor, pusher, SYNC);

        engine.requestPush("P", "msg");

        assertFalse(engine.isQueued("P"), "it cannot proceed unattended, so it leaves the outbox");
        assertSame(ProjectSyncStatus.CONFLICTED, engine.status("P", true), "and is flagged for the user to resolve");
    }

    @Test
    void statusCombinesSyncingConflictedDirtyAndReachability() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        SyncEngine engine = new SyncEngine(monitor, new RecordingPusher(), SYNC);

        engine.markSyncing("P");
        assertSame(ProjectSyncStatus.SYNCING, engine.status("P", true));
        engine.clearSyncing("P");

        engine.markConflicted("P");
        assertSame(ProjectSyncStatus.CONFLICTED, engine.status("P", true));
        engine.clearConflicted("P");

        assertSame(ProjectSyncStatus.DIRTY, engine.status("P", true));
        monitor.reportUnreachable();
        assertSame(ProjectSyncStatus.OFFLINE, engine.status("P", true));
        assertSame(ProjectSyncStatus.SYNCED, engine.status("P", false), "clean-while-offline is still synced");
    }

    @Test
    void theDrainStopsIfConnectivityDropsMidway() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        RecordingPusher pusher = new RecordingPusher();
        // Pushing the first project knocks the server offline; the second must not be attempted.
        pusher.beforeReturn = monitor::reportUnreachable;
        SyncEngine engine = new SyncEngine(monitor, pusher, SYNC);

        // Queue two offline, then come back online to trigger the drain.
        monitor.reportUnreachable();
        engine.requestPush("A", "a");
        engine.requestPush("B", "b");
        pusher.beforeReturn = monitor::reportUnreachable; // re-arm (reportReachable below flips it back)
        monitor.reportReachable();

        assertEquals(1, pusher.pushed.size(), "the drain stopped when the server dropped mid-way");
        assertTrue(engine.isQueued("A") ^ engine.isQueued("B"), "exactly one remains queued for the next reconnect");
    }

    @Test
    void statusListenersFireOnChanges() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        SyncEngine engine = new SyncEngine(monitor, new RecordingPusher(), SYNC);
        List<String> seen = new ArrayList<>();
        engine.addStatusListener((projectId, status) -> seen.add(projectId + "=" + status));

        engine.markSyncing("P");
        engine.clearSyncing("P");
        engine.markConflicted("P");

        assertEquals(List.of("P=SYNCING", "P=SYNCED", "P=CONFLICTED"), seen);
    }

    @Test
    void reconnectNowProbesAndDrains() {
        AtomicBoolean reachable = new AtomicBoolean(false);
        ConnectivityMonitor monitor = new ConnectivityMonitor(reachable::get, Connectivity.OFFLINE);
        RecordingPusher pusher = new RecordingPusher();
        SyncEngine engine = new SyncEngine(monitor, pusher, SYNC);

        engine.requestPush("P", "msg"); // offline → queued
        assertTrue(pusher.pushed.isEmpty());

        reachable.set(true);
        assertSame(Connectivity.ONLINE, engine.reconnectNow(), "the probe confirms reachability");
        assertEquals(List.of("P:msg"), pusher.pushed, "and the outbox drains");
    }

    @Test
    void closeUnsubscribesFromTheMonitor() {
        ConnectivityMonitor monitor = new ConnectivityMonitor(() -> true, Connectivity.ONLINE);
        RecordingPusher pusher = new RecordingPusher();
        SyncEngine engine = new SyncEngine(monitor, pusher, SYNC);
        engine.close();

        monitor.reportUnreachable();
        monitor.reportReachable(); // would drain if still subscribed
        engine.requestPush("P", "msg"); // closed → ignored
        assertTrue(pusher.pushed.isEmpty(), "a closed engine neither reacts to the monitor nor accepts requests");
    }
}
