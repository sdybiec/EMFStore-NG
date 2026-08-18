package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.host.DirectUiExecutor;
import com.humanfactor.emf.repository.clientkit.sync.OutboxPusher;
import com.humanfactor.emf.repository.clientkit.sync.SyncEngine.PushOutcome;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The relocated SDK orchestration (ADR 0011 phase 2) runs headless — no workbench, no {@code Display}, no server.
 * Constructs {@link AutoUpdateManager} and {@link OutboxPusher} with the SDK's headless bindings and drives their
 * disconnected paths, proving the orchestration no longer depends on the RCP.
 */
class SdkManagerHeadlessTest {

    private static AutoUpdateManager manager(AutoUpdateManager.WorldSource world) {
        return new AutoUpdateManager(world, new DirectUiExecutor(), new NoUiAutoUpdateReactions(),
                ConflictResolution.manual(), ConflictStatus.none());
    }

    @Test
    void autoUpdateManagerWithNoWorldWatchesNothing() {
        AutoUpdateManager m = manager(() -> null); // disconnected / turned off
        m.resync();               // no world → no watchers, no throw
        m.retryDeferred("proj");  // safe no-op — nothing is watched
        m.retryDeferredAll();
        m.close();                // releases the background opener
    }

    @Test
    void autoUpdateManagerRejectsNullCollaborators() {
        AutoUpdateManager.WorldSource world = () -> null;
        assertThrows(NullPointerException.class, () -> new AutoUpdateManager(
                null, new DirectUiExecutor(), new NoUiAutoUpdateReactions(),
                ConflictResolution.manual(), ConflictStatus.none()));
        assertThrows(NullPointerException.class, () -> new AutoUpdateManager(
                world, null, new NoUiAutoUpdateReactions(), ConflictResolution.manual(), ConflictStatus.none()));
        assertThrows(NullPointerException.class, () -> new AutoUpdateManager(
                world, new DirectUiExecutor(), null, ConflictResolution.manual(), ConflictStatus.none()));
        assertThrows(NullPointerException.class, () -> new AutoUpdateManager(
                world, new DirectUiExecutor(), new NoUiAutoUpdateReactions(), null, ConflictStatus.none()));
        assertThrows(NullPointerException.class, () -> new AutoUpdateManager(
                world, new DirectUiExecutor(), new NoUiAutoUpdateReactions(), ConflictResolution.manual(), null));
    }

    @Test
    void outboxPusherFailsWhenDisconnected() {
        OutboxPusher pusher = new OutboxPusher(new OutboxPusher.ProjectSource() {
            @Override public RepositoryHttpClient client() {
                return null; // disconnected
            }
            @Override public ProjectSpaceView project(String projectId) {
                return null;
            }
            @Override public String author() {
                return "";
            }
        }, ConflictResolution.manual(), new DirectUiExecutor());
        assertEquals(PushOutcome.FAILED, pusher.push("proj", "msg")); // no client → keep it queued
    }

    @Test
    void outboxPusherRejectsNullCollaborators() {
        OutboxPusher.ProjectSource source = new OutboxPusher.ProjectSource() {
            @Override public RepositoryHttpClient client() {
                return null;
            }
            @Override public ProjectSpaceView project(String projectId) {
                return null;
            }
            @Override public String author() {
                return "";
            }
        };
        assertThrows(NullPointerException.class,
                () -> new OutboxPusher(null, ConflictResolution.manual(), new DirectUiExecutor()));
        assertThrows(NullPointerException.class,
                () -> new OutboxPusher(source, null, new DirectUiExecutor()));
        assertThrows(NullPointerException.class,
                () -> new OutboxPusher(source, ConflictResolution.manual(), null));
    }

    @Test
    void presenceManagerWithDisconnectedWorldIsQuiet() {
        PresenceManager.World disconnected =
                new PresenceManager.World(null, false, List.of(), Duration.ofSeconds(20), true, "me");
        PresenceManager m = new PresenceManager(() -> disconnected);
        m.resync();                       // no connection → no channels opened, no throw
        assertTrue(m.peersIn("proj").isEmpty());
        m.announceHere("proj", null);     // safe with no open channel
        m.close();
    }

    @Test
    void presenceManagerRejectsNullWorld() {
        assertThrows(NullPointerException.class, () -> new PresenceManager(null));
    }

    @Test
    void headlessSeamDefaults() {
        assertFalse(ConflictResolution.manual().isAutomatic("proj"));
        assertFalse(ConflictResolution.manual().resolve("proj", null, "v0"));
        ConflictStatus.none().markConflicted("proj"); // no-op, no throw
        ConflictStatus.none().clearConflicted("proj");
        assertFalse(new NoUiAutoUpdateReactions().openMergeWizard("proj", null, null));
    }
}
