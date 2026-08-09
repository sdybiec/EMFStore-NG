package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.EditViewHttpClient;
import com.humanfactor.emf.repository.transport.http.server.EditViewHttpServer;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.editsession.server.EditSessionHost;
import com.humanfactor.emf.repository.editsession.server.EditViewProtocol;
import com.humanfactor.emf.repository.editsession.ViewSnapshot;
import com.humanfactor.emf.repository.editsession.ViewCommand.SetAttribute;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.client.ClientEditSessionSdkFactory;
import com.humanfactor.emf.repository.transport.ServerExchange;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.WireCodec;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import javax.net.ssl.SSLContext;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The Tier B edit-view transport hosted on the embedded <b>Jetty 12</b> provider: the identical
 * {@link EditViewHttpServer} routing that runs on the JDK default (see {@code EditViewHttpTransportTest}) serves
 * through a {@link JettyHttpServer} over the {@link ServerExchange} seam, and the real
 * {@link EditViewHttpClient} completes the open → dispatch → commit round trip. Also proves the shared Jetty
 * connector gives the edit-view path <b>HTTP/2</b> — h2c over cleartext and h2 by ALPN over TLS.
 */
class JettyEditViewTransportTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    private SessionManager sessions;
    private EditViewHttpServer editView; // constructed for its handle(ServerExchange) routing; Jetty hosts it
    private JettyHttpServer jetty;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        InMemoryNotificationTransport transport = new InMemoryNotificationTransport();
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(transport), sessions, acl);
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), secured, 8).withNotifications(transport);
        editView = new EditViewHttpServer(new EditViewProtocol(host), sessions, 0);

        var alice = sessions.login(new Credentials("alice", "pw"));
        secured.share(alice.id(), "lib", library(), new LogMessage("alice", Instant.EPOCH, "seed"));

        jetty = new JettyHttpServer(editView::handle, 0).start();
    }

    @AfterEach
    void tearDown() {
        if (jetty != null) {
            jetty.stop();
        }
        if (editView != null) {
            editView.stop(); // releases the (unused) JDK socket its constructor bound
        }
    }

    @Test
    void openDispatchCommitRoundTripsOverJetty() {
        EditViewHttpClient c = new EditViewHttpClient(
                URI.create("http://localhost:" + jetty.port()), HttpClient.newHttpClient());
        c.login("alice", "pw");

        ViewSnapshot opened = c.open("v", "lib");
        assertEquals("orig", title(opened));
        assertFalse(opened.hasPending());

        ViewSnapshot committed = c.commit("v", "over jetty");
        assertEquals("orig", title(committed));

        c.dispatch("v", new SetAttribute("b0", "title", "edited"));
        assertEquals("edited", title(c.commit("v", "again")));
        assertEquals("edited", title(c.open("v2", "lib"))); // durable: a fresh view sees it
    }

    @Test
    void theCleartextConnectorNegotiatesHttp2OverH2c() throws Exception {
        // A fresh HTTP/2 client whose first request is a GET upgrades the cleartext connection to h2c against
        // Jetty's HTTP/2 connector — the same connector the repository and admin JSON servers use.
        HttpClient h2 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
        var request = java.net.http.HttpRequest.newBuilder(
                URI.create("http://localhost:" + jetty.port() + "/")).GET().build();
        var response = h2.send(request, java.net.http.HttpResponse.BodyHandlers.discarding());

        assertEquals(200, response.statusCode());
        assertEquals(HttpClient.Version.HTTP_2, response.version(), "h2c negotiated over cleartext");
    }

    @Test
    void negotiatesHttp2OverTls() throws Exception {
        SSLContext tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        JettyHttpServer tlsServer = new JettyHttpServer(editView::handle, 0, tls).start();
        try {
            EditViewHttpClient c = EditViewHttpClient.https(
                    URI.create("https://localhost:" + tlsServer.port()), tls);
            c.login("alice", "pw");
            assertEquals("orig", title(c.open("v", "lib")));
            // ALPN negotiated HTTP/2 over TLS against the Jetty provider.
            assertEquals(HttpClient.Version.HTTP_2, c.httpVersion());
        } finally {
            tlsServer.stop();
        }
    }

    private static String title(ViewSnapshot snapshot) {
        return String.valueOf(WireCodec.decodeProject(snapshot.model()).element(BOOK).getAttribute("title"));
    }

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "orig");
        project.addElement(book);
        return project;
    }
}
