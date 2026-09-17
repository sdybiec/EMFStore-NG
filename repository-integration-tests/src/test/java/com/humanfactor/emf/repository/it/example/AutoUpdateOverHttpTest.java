package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateEvent;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdater;
import com.humanfactor.emf.repository.clientkit.realtime.NotificationTransportCommitNotifier;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end real-time auto-update over HTTP: client A commits, the server publishes a {@code VersionEvent}, and
 * client B's {@link AutoUpdater} — driven by {@link NotificationTransportCommitNotifier} over the version-event
 * bus and applying through {@link ControllerSyncGateway} — pulls A's change into B's project space without B
 * clicking Update.
 */
class AutoUpdateOverHttpTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private AsyncNotificationTransport bus;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        bus = new AsyncNotificationTransport();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus);
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(4).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
        if (bus != null) {
            bus.shutdown();
        }
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    @Test
    void clientBAutoUpdatesWhenClientACommits() throws Exception {
        // A shares a project with one element and both clients check it out at v0.
        RepositoryHttpClient a = login();
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Thing"));
        VersionId v0 = a.share("P", initial, LOG);

        RepositoryHttpClient b = login();
        CheckoutResult coA = a.checkout("P", Branch.DEFAULT);
        CheckoutResult coB = b.checkout("P", Branch.DEFAULT);
        ProjectSpace aSpace = new ProjectSpace("P", coA.project(), coA.version());
        ProjectSpace bSpace = new ProjectSpace("P", coB.project(), coB.version());

        // B watches for remote commits and auto-updates.
        CountDownLatch applied = new CountDownLatch(1);
        AtomicReference<AutoUpdateEvent> seen = new AtomicReference<>();
        try (AutoUpdater updater = new AutoUpdater("P", Branch.DEFAULT,
                new ControllerSyncGateway(b, bSpace), new NotificationTransportCommitNotifier(bus))) {
            updater.addListener(event -> {
                seen.set(event);
                applied.countDown();
            });
            updater.start();

            // A edits and commits over HTTP → server publishes a VersionEvent → B auto-updates.
            aSpace.record(new AttributeOperation(X, "name", null, "n1"));
            VersionId v1 = new ControllerSyncGateway(a, aSpace).commit(LOG).newVersion();

            assertTrue(applied.await(10, TimeUnit.SECONDS), "B auto-updated within the timeout");
            assertTrue(seen.get().wasApplied(), "the remote change was integrated");
            assertEquals(v1, bSpace.baseVersion(), "B advanced to A's new version");
            assertEquals("n1", bSpace.project().element(X).getAttribute("name"), "A's edit is now in B's space");
            assertTrue(!v0.equals(v1));
        }
        aSpace.close();
        bSpace.close();
    }

    /** A {@link NotificationTransport} that delivers asynchronously, so the server's commit thread never blocks. */
    private static final class AsyncNotificationTransport implements NotificationTransport {
        private final Map<String, List<Consumer<VersionEvent>>> subscribers = new ConcurrentHashMap<>();
        private final ExecutorService delivery = Executors.newSingleThreadExecutor();

        @Override
        public void subscribe(String projectId, Consumer<VersionEvent> listener) {
            subscribers.computeIfAbsent(projectId, k -> new CopyOnWriteArrayList<>()).add(listener);
        }

        @Override
        public void publish(VersionEvent event) {
            List<Consumer<VersionEvent>> forProject = subscribers.get(event.projectId());
            if (forProject != null) {
                for (Consumer<VersionEvent> listener : forProject) {
                    delivery.submit(() -> listener.accept(event));
                }
            }
        }

        void shutdown() {
            delivery.shutdownNow();
        }
    }
}
