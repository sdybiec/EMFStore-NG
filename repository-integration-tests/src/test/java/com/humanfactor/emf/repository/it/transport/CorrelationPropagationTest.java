package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.logging.CorrelationContext;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Proves the correlation id crosses the wire (production-readiness PROD-03): a client that opens a
 * {@link CorrelationContext} scope stamps its id on the {@value CorrelationContext#HEADER} header, the
 * server's request dispatcher re-establishes that same id on its own thread, and any work it does under
 * that request — here, publishing a {@link VersionEvent} — observes the client's id. One id, end to end.
 */
class CorrelationPropagationTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;
    private final AtomicReference<String> serverSideId = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw-alice");
        SessionManager sessions = new SessionManager(users);

        // Capture the correlation id visible on the server thread at the moment it does request work.
        NotificationTransport capture = new NotificationTransport() {
            @Override
            public void publish(VersionEvent event) {
                serverSideId.set(CorrelationContext.correlationId());
            }

            @Override
            public void subscribe(String projectId, java.util.function.Consumer<VersionEvent> listener) {
                // Unused: this test only observes the publish path.
            }
        };
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(capture);
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());

        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void clientCorrelationIdReachesTheServerThread() {
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw-alice");
        VersionId base = client.share("proj", bookProject(), log);

        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);

        // The client drives the commit under a known correlation id; the server publishes a VersionEvent
        // during that commit, and our capture transport records the id live on the server thread.
        try (CorrelationContext.Scope s = CorrelationContext.begin("trace-42")) {
            client.commit("proj", Branch.DEFAULT, base, cp, log);
        }

        assertEquals("trace-42", serverSideId.get(), "server thread saw the client's correlation id");
    }

    @Test
    void serverMintsAnIdWhenTheClientSendsNone() {
        // Outside any client scope the client still stamps a freshly minted id (currentOrNew), so the
        // server always has a correlation id — never null — even for a client that never opened a scope.
        assertNull(CorrelationContext.correlationId());

        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw-alice");
        VersionId base = client.share("proj", bookProject(), log);

        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        client.commit("proj", Branch.DEFAULT, base, cp, log);

        assertNotNull(serverSideId.get(), "server minted a correlation id even with no client scope");
    }
}
