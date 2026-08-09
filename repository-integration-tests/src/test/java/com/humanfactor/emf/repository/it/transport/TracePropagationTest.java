package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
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
import com.humanfactor.emf.repository.tracing.SpanContext;
import com.humanfactor.emf.repository.tracing.TraceContext;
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

/**
 * Proves the distributed trace crosses the wire (production-readiness PROD-07): a client that opens a
 * {@link TraceContext} scope stamps its {@code traceparent} on the request, and the server continues the
 * <i>same trace</i> on its own thread — so a client span and a server span share one trace id.
 */
class TracePropagationTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;
    private final AtomicReference<String> serverTraceId = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw-alice");
        SessionManager sessions = new SessionManager(users);

        NotificationTransport capture = new NotificationTransport() {
            @Override
            public void publish(VersionEvent event) {
                SpanContext ctx = TraceContext.current();
                serverTraceId.set(ctx == null ? null : ctx.traceId());
            }

            @Override
            public void subscribe(String projectId, java.util.function.Consumer<VersionEvent> listener) {
            }
        };
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(capture);
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());

        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        TraceContext.set(null);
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
    void clientTraceIdReachesTheServerThread() {
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw-alice");
        VersionId base = client.share("proj", bookProject(), log);

        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        SpanContext clientTrace = SpanContext.root();
        try (TraceContext.Scope s = TraceContext.begin(clientTrace.toTraceparent())) {
            client.commit("proj", Branch.DEFAULT, base, cp, log);
        }

        assertEquals(clientTrace.traceId(), serverTraceId.get(), "server continued the client's trace");
    }

    @Test
    void serverStartsaTraceWhenClientSendsNone() {
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw-alice");
        VersionId base = client.share("proj", bookProject(), log);

        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        client.commit("proj", Branch.DEFAULT, base, cp, log); // no client-side scope

        assertNotNull(serverTraceId.get(), "server minted a trace even with no client scope");
    }
}
