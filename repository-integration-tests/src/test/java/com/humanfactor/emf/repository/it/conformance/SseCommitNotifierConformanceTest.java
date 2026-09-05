package com.humanfactor.emf.repository.it.conformance;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.realtime.RemoteCommitNotifier;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.testkit.RemoteCommitNotifierContract;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.NotificationTransport;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * {@link SseCommitNotifier} against the shared contract, over a real Jetty server and a real
 * {@code GET /projects/{id}/events} stream.
 *
 * <p>The other binding shares an in-process bus with the server; this one shares nothing but HTTP, so it is the run
 * where the contract's bounded awaits and its witness-ordered negatives have to do real work. Every event here
 * crosses a socket, and "the closed watch never received the second commit" is asserted at the moment an open watch
 * on the same project did.
 */
class SseCommitNotifierConformanceTest extends RemoteCommitNotifierContract {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private RepositoryHttpClient client;
    private RemoteCommitNotifier notifier;
    private final Map<String, ProjectSpace> spaces = new HashMap<>();
    private int edits;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        NotificationTransport bus = new InMemoryNotificationTransport(); // server-side only — the client uses SSE
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus);
        SecuredRepositoryService secured =
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(8).withNotifications(bus).start();

        client = new RepositoryHttpClient(URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
        notifier = new SseCommitNotifier(client);

        for (String projectId : List.of(projectId(), otherProjectId())) {
            InMemoryProject initial = new InMemoryProject();
            initial.addElement(ModelElement.create(X, "Thing"));
            client.share(projectId, initial, LOG);
            CheckoutResult checkout = client.checkout(projectId, Branch.DEFAULT);
            spaces.put(projectId, new ProjectSpace(projectId, checkout.project(), checkout.version()));
        }
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Override
    protected RemoteCommitNotifier notifier() {
        return notifier;
    }

    @Override
    protected VersionId commitTo(String projectId) {
        ProjectSpace space = spaces.get(projectId);
        String previous = (String) space.project().element(X).getAttribute("name");
        AttributeOperation edit = new AttributeOperation(X, "name", previous, "n" + (++edits));
        edit.apply(space.project());
        space.record(edit);
        return new ControllerSyncGateway(client, space).commit(LOG).newVersion();
    }
}
