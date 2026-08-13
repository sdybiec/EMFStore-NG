package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateEvent;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdater;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.config.ConfigSource;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the live version-event SSE wiring in {@link ServerLauncher} — the "watch client B update the moment client A
 * commits" behavior the multi-user demo relies on. Unlike {@code AutoUpdateOverSseTest}, which wires the notification
 * transport by hand, this drives a node through the <em>actual launcher</em> (the same code path the standalone
 * {@code ServerLauncher.main} and the workbench's Local Vellum child use), so it proves the launcher attaches the bus
 * to both the publishing {@code RepositoryService} and the {@code GET /projects/{id}/events} SSE stream.
 *
 * <p>Two clients (A and B) log in as {@code admin} to one launched node. B subscribes over the remote SSE stream via
 * {@link AutoUpdater}/{@link SseCommitNotifier}; when A commits over HTTP, the server pushes a {@code VersionEvent} and
 * B auto-updates without polling. The second test flips {@code vellum.events.enabled=false} and asserts the stream is
 * heartbeat-only (no live push), while a manual {@code update()} still catches B up — because notifications are
 * best-effort hints and pull remains authoritative.
 */
class LauncherLiveSseAutoUpdateTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("admin", Instant.ofEpochSecond(1_700), "edit");

    @Test
    void defaultLauncherPushesCommitsLiveSoClientBAutoUpdates() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(standalone(/* eventsEnabled */ true))) {
            RepositoryHttpClient a = login(node);
            RepositoryHttpClient b = login(node);

            InMemoryProject initial = new InMemoryProject();
            initial.addElement(ModelElement.create(X, "Thing"));
            VersionId v0 = a.share("P", initial, LOG);
            ProjectSpace aSpace = space(a);
            ProjectSpace bSpace = space(b);

            CountDownLatch applied = new CountDownLatch(1);
            AtomicReference<AutoUpdateEvent> seen = new AtomicReference<>();
            try (AutoUpdater updater = new AutoUpdater("P", Branch.DEFAULT,
                    new ControllerSyncGateway(b, bSpace), new SseCommitNotifier(b))) {
                updater.addListener(event -> {
                    seen.set(event);
                    applied.countDown();
                });
                updater.start(); // subscribe blocks until the SSE stream is connected, so no event is missed

                aSpace.record(new AttributeOperation(X, "name", null, "n1"));
                VersionId v1 = new ControllerSyncGateway(a, aSpace).commit(LOG).newVersion();

                assertTrue(applied.await(10, TimeUnit.SECONDS),
                        "B auto-updated over the launcher's SSE stream within the timeout");
                assertTrue(seen.get().wasApplied(), "the remote change was integrated");
                assertEquals(v1, bSpace.baseVersion(), "B advanced to A's new version");
                assertEquals("n1", bSpace.project().element(X).getAttribute("name"), "A's edit is now in B's space");
                assertFalse(v0.equals(v1), "the commit advanced the version");
            }
        }
    }

    @Test
    void eventsDisabledLeavesTheStreamHeartbeatOnly_butManualUpdateStillCatchesUp() throws Exception {
        try (ServerLauncher.Node node = ServerLauncher.launch(standalone(/* eventsEnabled */ false))) {
            RepositoryHttpClient a = login(node);
            RepositoryHttpClient b = login(node);

            InMemoryProject initial = new InMemoryProject();
            initial.addElement(ModelElement.create(X, "Thing"));
            a.share("P", initial, LOG);
            ProjectSpace aSpace = space(a);
            ProjectSpace bSpace = space(b);

            CountDownLatch applied = new CountDownLatch(1);
            try (AutoUpdater updater = new AutoUpdater("P", Branch.DEFAULT,
                    new ControllerSyncGateway(b, bSpace), new SseCommitNotifier(b))) {
                updater.addListener(event -> applied.countDown());
                updater.start();

                aSpace.record(new AttributeOperation(X, "name", null, "n1"));
                VersionId v1 = new ControllerSyncGateway(a, aSpace).commit(LOG).newVersion();

                assertFalse(applied.await(3, TimeUnit.SECONDS),
                        "with events disabled the stream only heartbeats — no live push to B");
                assertFalse(v1.equals(bSpace.baseVersion()), "B has not advanced from the live stream");
            }

            // Pull remains authoritative: a manual update still integrates A's commit even with live events off.
            UpdateResult pulled = new ControllerSyncGateway(b, bSpace).update();
            assertTrue(pulled.status() == UpdateResult.Status.UPDATED || pulled.status() == UpdateResult.Status.MERGED,
                    "a manual update catches B up");
            assertEquals("n1", bSpace.project().element(X).getAttribute("name"), "A's edit is now in B's space");
        }
    }

    // ---- helpers ----

    /** A standalone in-memory node (ephemeral ports, admin/admin) with version-event SSE on or off. */
    private static ServerLauncher.Config standalone(boolean eventsEnabled) {
        com.humanfactor.emf.repository.config.Config cfg = com.humanfactor.emf.repository.config.Config.of(
                ConfigSource.map(Map.of(
                        "vellum.repository.port", "0",
                        "vellum.admin.port", "0",
                        "vellum.users", "admin:admin",
                        "vellum.events.enabled", Boolean.toString(eventsEnabled))));
        return ServerLauncher.Config.from(cfg);
    }

    private static RepositoryHttpClient login(ServerLauncher.Node node) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        client.login("admin", "admin");
        return client;
    }

    private static ProjectSpace space(RepositoryHttpClient client) {
        CheckoutResult checkout = client.checkout("P", Branch.DEFAULT);
        return new ProjectSpace("P", checkout.project(), checkout.version());
    }
}
