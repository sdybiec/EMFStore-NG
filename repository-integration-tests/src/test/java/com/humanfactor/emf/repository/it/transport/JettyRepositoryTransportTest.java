package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAclStore;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.ServerExchange;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Jetty 12 HTTP-provider binding drives the <em>identical</em> {@code RepositoryHttpServer} routing the JDK
 * default does — the real {@link RepositoryHttpClient} completes a full session (login, share, checkout,
 * commit) and both streaming directions (checkout-stream / commit-stream, the chunked paths) against a
 * Jetty-hosted {@code handle(ServerExchange)}. Proves the {@link ServerExchange} seam makes the embedded server
 * a drop-in provider.
 */
class JettyRepositoryTransportTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");
    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    private JettyHttpServer jetty;
    private RepositoryHttpClient client;

    /** A repository server used only for its {@code handle(ServerExchange)} routing — never started itself. */
    private static RepositoryHttpServer newRepoServer() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("admin", "pw");
        SessionManager sessions = new SessionManager(users);
        var service = new RepositoryService(new InMemoryPersistenceProvider());
        var secured = new SecuredRepositoryService(service, sessions,
                new AclAuthorizationStrategy(new InMemoryAclStore()));
        return new RepositoryHttpServer(secured, sessions, 0);
    }

    @BeforeEach
    void setUp() {
        jetty = new JettyHttpServer(newRepoServer()::handle, 0)
                .withRequestTimeout(Duration.ofSeconds(30))
                .start();
        client = new RepositoryHttpClient(
                URI.create("http://localhost:" + jetty.port()), HttpClient.newHttpClient());
    }

    @AfterEach
    void tearDown() {
        if (jetty != null) {
            jetty.stop();
        }
    }

    @Test
    void aFullSessionRoundTripsOverJetty() {
        client.login("admin", "pw");

        VersionId v0 = client.share("lib", book("dune"), LOG);
        CheckoutResult co = client.checkout("lib", Branch.DEFAULT);
        assertEquals(v0, co.version());
        assertEquals("dune", co.project().element(BOOK).getAttribute("title"));

        // A commit (POST body) then a re-checkout reflect the new state.
        VersionId v1 = client.commit("lib", Branch.DEFAULT, v0, retitle("worlds"), LOG);
        assertEquals(v1, client.headOf("lib", Branch.DEFAULT));
        assertEquals("worlds", client.checkout("lib", Branch.DEFAULT).project().element(BOOK).getAttribute("title"));

        // The default HTTP/2 client negotiates h2c with Jetty's cleartext HTTP/2 connector.
        assertEquals(HttpClient.Version.HTTP_2, client.httpVersion());
    }

    @Test
    void streamingDirectionsWorkOverJetty() {
        client.login("admin", "pw");
        VersionId v0 = client.share("lib", book("a"), LOG);

        // Streaming checkout (NDJSON, chunked response) resolves the same snapshot.
        CheckoutResult streamed = client.checkoutStream("lib", Branch.DEFAULT);
        assertEquals(v0, streamed.version());
        assertEquals("a", streamed.project().element(BOOK).getAttribute("title"));

        // Streaming commit (NDJSON, chunked request) appends and is visible.
        VersionId v1 = client.commitStream("lib", Branch.DEFAULT, v0, retitle("b"), LOG, null);
        assertEquals(v1, client.headOf("lib", Branch.DEFAULT));
    }

    @Test
    void httpsRoundTripsOverJettyWithAReloadableContext() throws Exception {
        javax.net.ssl.SSLContext tls = com.humanfactor.emf.repository.transport.Tls.fromKeyStore(
                java.nio.file.Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()),
                "changeit".toCharArray());
        var reloadable = new com.humanfactor.emf.repository.resilience.ReloadableSslContext(tls);
        JettyHttpServer tlsServer = new JettyHttpServer(newRepoServer()::handle, 0, reloadable).start();
        try {
            RepositoryHttpClient https = RepositoryHttpClient.https(
                    URI.create("https://localhost:" + tlsServer.port()), tls);
            https.login("admin", "pw");
            VersionId v0 = https.share("lib", book("tls"), LOG);
            assertEquals(v0, https.checkout("lib", Branch.DEFAULT).version());
            // The RepositoryHttpClient negotiated HTTP/2 with the Jetty provider over TLS (ALPN).
            assertEquals(HttpClient.Version.HTTP_2, https.httpVersion());
        } finally {
            tlsServer.stop();
        }
    }

    @Test
    void negotiatesHttp2OverTls() throws Exception {
        javax.net.ssl.SSLContext tls = com.humanfactor.emf.repository.transport.Tls.fromKeyStore(
                java.nio.file.Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()),
                "changeit".toCharArray());
        JettyHttpServer tlsServer = new JettyHttpServer(newRepoServer()::handle, 0, tls).start();
        try {
            HttpClient h2 = HttpClient.newBuilder()
                    .sslContext(tls).version(HttpClient.Version.HTTP_2).build();
            var request = java.net.http.HttpRequest.newBuilder(
                    URI.create("https://localhost:" + tlsServer.port() + "/metrics")).GET().build();
            var response = h2.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertEquals(HttpClient.Version.HTTP_2, response.version(), "ALPN negotiated HTTP/2 over TLS");
            org.junit.jupiter.api.Assertions.assertTrue(
                    response.body().contains("vellum_http_requests_total"), response.body());
        } finally {
            tlsServer.stop();
        }
    }

    private InMemoryProject book(String title) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(BOOK, "Book");
        e.setAttribute("title", title);
        p.addElement(e);
        return p;
    }

    private ChangePackage retitle(String to) {
        return new ChangePackage(List.of(retitleOp(to)), LOG);
    }

    private AbstractOperation retitleOp(String to) {
        return new AttributeOperation(BOOK, "title", null, to);
    }
}
