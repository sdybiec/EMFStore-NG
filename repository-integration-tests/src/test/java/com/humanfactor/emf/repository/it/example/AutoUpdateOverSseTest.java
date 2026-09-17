package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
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
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end real-time auto-update over a <b>remote</b> HTTP server via SSE (Path B): client B subscribes to
 * {@code GET /projects/&#123;id&#125;/events} through {@link SseCommitNotifier}; when client A commits, the server
 * pushes a {@code VersionEvent} down B's SSE stream and B's {@link AutoUpdater} pulls A's change in — no polling,
 * no in-process bus sharing between clients.
 */
class AutoUpdateOverSseTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        NotificationTransport bus = new InMemoryNotificationTransport(); // server-side only
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus);
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(6).withNotifications(bus).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    @Test
    void clientBAutoUpdatesOverSseWhenClientACommits() throws Exception {
        RepositoryHttpClient a = login();
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Thing"));
        VersionId v0 = a.share("P", initial, LOG);

        RepositoryHttpClient b = login();
        CheckoutResult coA = a.checkout("P", Branch.DEFAULT);
        CheckoutResult coB = b.checkout("P", Branch.DEFAULT);
        ProjectSpace aSpace = new ProjectSpace("P", coA.project(), coA.version());
        ProjectSpace bSpace = new ProjectSpace("P", coB.project(), coB.version());

        CountDownLatch applied = new CountDownLatch(1);
        AtomicReference<AutoUpdateEvent> seen = new AtomicReference<>();

        // B watches over the remote SSE stream; subscribe blocks until connected, so no event is missed.
        try (AutoUpdater updater = new AutoUpdater("P", Branch.DEFAULT,
                new ControllerSyncGateway(b, bSpace), new SseCommitNotifier(b))) {
            updater.addListener(event -> {
                seen.set(event);
                applied.countDown();
            });
            updater.start();

            // A edits and commits over HTTP → server pushes a VersionEvent down B's SSE stream.
            aSpace.record(new AttributeOperation(X, "name", null, "n1"));
            VersionId v1 = new ControllerSyncGateway(a, aSpace).commit(LOG).newVersion();

            assertTrue(applied.await(10, TimeUnit.SECONDS), "B auto-updated over SSE within the timeout");
            assertTrue(seen.get().wasApplied(), "the remote change was integrated");
            assertEquals(v1, bSpace.baseVersion(), "B advanced to A's new version");
            assertEquals("n1", bSpace.project().element(X).getAttribute("name"), "A's edit is now in B's space");
            assertTrue(!v0.equals(v1));
        }
        aSpace.close();
        bSpace.close();
    }

    @Test
    void theEventFrameCarriesProjectBranchAndVersion() throws Exception {
        RepositoryHttpClient a = login();
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Thing"));
        a.share("P", initial, LOG);
        CheckoutResult co = a.checkout("P", Branch.DEFAULT);
        ProjectSpace aSpace = new ProjectSpace("P", co.project(), co.version());

        List<VersionEvent> events = new ArrayList<>();
        CountDownLatch got = new CountDownLatch(1);
        try (AutoCloseable sub = a.subscribeVersionEvents("P", event -> {
            events.add(event);
            got.countDown();
        })) {
            aSpace.record(new AttributeOperation(X, "name", null, "n1"));
            VersionId v1 = new ControllerSyncGateway(a, aSpace).commit(LOG).newVersion();

            assertTrue(got.await(10, TimeUnit.SECONDS), "received the SSE frame");
            VersionEvent event = events.get(0);
            assertEquals("P", event.projectId());
            assertEquals(Branch.DEFAULT, event.branch());
            assertEquals(v1, event.version());
        }
        aSpace.close();
    }
}
