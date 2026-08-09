package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.NodeDrainingException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.admin.health.HealthProbe;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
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
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A real client↔server exercise of the {@code /healthz} and {@code /readyz} probes and the drain gate
 * (production-readiness PROD-04) over genuine TLS: an orchestrator's raw GETs hit the unauthenticated
 * probes, a failing dependency flips {@code /readyz} to 503, and once the node drains, new commits are
 * refused while reads keep working.
 */
class HealthEndpointTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    private SSLContext tls;
    private HttpClient raw;
    private RepositoryHttpServer server;
    private URI baseUri;
    private NodeHealth health;
    private final AtomicBoolean dbReachable = new AtomicBoolean(true);

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        raw = HttpClient.newBuilder().sslContext(tls).build();

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw-alice");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());

        // A toggleable readiness probe standing in for a store/keyring reachability check.
        health = new NodeHealth().addReadinessProbe(HealthProbe.of("db", () -> {
            if (!dbReachable.get()) {
                throw new IllegalStateException("store unreachable");
            }
        }));

        server = new RepositoryHttpServer(secured, sessions, 0, tls).withHealth(health).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        // No session header — the probes must answer unauthenticated.
        HttpRequest req = HttpRequest.newBuilder(baseUri.resolve(path)).GET().build();
        return raw.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void healthzIsAliveAndUnauthenticated() throws Exception {
        HttpResponse<String> resp = get("/healthz");
        assertEquals(200, resp.statusCode());
        assertTrue(resp.body().contains("alive"));
    }

    @Test
    void readyzIsReadyWhenDependenciesAreReachable() throws Exception {
        HttpResponse<String> resp = get("/readyz");
        assertEquals(200, resp.statusCode());
        assertTrue(resp.body().contains("\"ready\":true"));
        assertTrue(resp.body().contains("RUNNING"));
        assertTrue(resp.body().contains("db"));
    }

    @Test
    void readyzReturns503WhenAProbeFails() throws Exception {
        dbReachable.set(false); // the store went unreachable
        HttpResponse<String> resp = get("/readyz");
        assertEquals(503, resp.statusCode());
        assertTrue(resp.body().contains("\"ready\":false"));
        assertTrue(resp.body().contains("store unreachable"));

        // ...but the process is still LIVE, so the orchestrator must not restart it.
        assertEquals(200, get("/healthz").statusCode());
    }

    @Test
    void healthzFailsOnceMarkedFatal() throws Exception {
        health.markFatal();
        assertEquals(503, get("/healthz").statusCode());
    }

    @Test
    void drainingFlipsReadyzAndRefusesNewCommitsButServesReads() throws Exception {
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw-alice");
        VersionId base = client.share("proj", bookProject(), log);

        health.beginDrain();

        // /readyz now reports draining → the LB pulls the node from rotation.
        HttpResponse<String> ready = get("/readyz");
        assertEquals(503, ready.statusCode());
        assertTrue(ready.body().contains("DRAINING"));

        // A new commit is refused with a draining error the client reconstructs.
        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        assertThrows(NodeDrainingException.class, () -> client.commit("proj", Branch.DEFAULT, base, cp, log));

        // ...yet reads still work: in-flight and read traffic are unaffected by drain.
        assertEquals(base, client.headOf("proj", Branch.DEFAULT));
        assertEquals(1, client.history("proj", Branch.DEFAULT).size());
    }

    @Test
    void shareIsAlsoRefusedWhileDraining() throws Exception {
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw-alice");
        health.beginDrain();
        assertThrows(NodeDrainingException.class, () -> client.share("proj2", bookProject(), log));
    }
}
