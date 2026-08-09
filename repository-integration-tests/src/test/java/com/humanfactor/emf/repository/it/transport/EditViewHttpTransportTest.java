package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.EditViewHttpClient;
import com.humanfactor.emf.repository.transport.http.server.EditViewHttpServer;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.editsession.server.EditSessionHost;
import com.humanfactor.emf.repository.editsession.EditSessionUnavailableException;
import com.humanfactor.emf.repository.editsession.server.EditViewProtocol;
import com.humanfactor.emf.repository.editsession.ViewSnapshot;
import com.humanfactor.emf.repository.editsession.SessionEvent;
import com.humanfactor.emf.repository.editsession.ViewCommand.SetAttribute;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.client.ClientEditSessionSdkFactory;
import com.humanfactor.emf.repository.transport.WireCodec;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A real client↔server round trip for the Tier B view transport ({@link EditViewHttpServer} +
 * {@link EditViewHttpClient}): open/dispatch/commit over HTTP return the same {@link ViewSnapshot}s the
 * in-process protocol does, a peer's commit is delivered to a subscribed view over SSE, and server statuses map
 * back to their exception types (409 commit-rejected, 503 at-capacity, 400 unknown view).
 */
class EditViewHttpTransportTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");

    private SecuredRepositoryService server;
    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private EditViewHttpServer http;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        sessions = new SessionManager(users);
        acl = new AclAuthorizationStrategy();
        InMemoryNotificationTransport transport = new InMemoryNotificationTransport();
        server = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(transport), sessions, acl);
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8).withNotifications(transport);
        http = new EditViewHttpServer(new EditViewProtocol(host), sessions, 0).start();

        var alice = sessions.login(new Credentials("alice", "pw"));
        server.share(alice.id(), "lib", library(), new LogMessage("alice", Instant.EPOCH, "seed"));
        acl.grant("lib", "bob", Role.WRITER);
    }

    @AfterEach
    void tearDown() {
        if (http != null) {
            http.stop();
        }
    }

    private EditViewHttpClient client() {
        return new EditViewHttpClient(URI.create("http://localhost:" + http.port()), HttpClient.newHttpClient());
    }

    @Test
    void openDispatchAndCommitRoundTripOverHttp() {
        EditViewHttpClient c = client();
        c.login("alice", "pw");

        ViewSnapshot opened = c.open("v", "lib");
        assertEquals("orig", title(opened));
        assertFalse(opened.hasPending());

        ViewSnapshot edited = c.dispatch("v", new SetAttribute("b0", "title", "edited"));
        assertEquals("edited", title(edited));
        assertTrue(edited.hasPending());

        ViewSnapshot committed = c.commit("v", "over http");
        assertEquals("edited", title(committed));
        assertFalse(committed.hasPending());

        // Durable: a brand-new view (a fresh checkout) sees the committed state.
        assertEquals("edited", title(c.open("v2", "lib")));
    }

    @Test
    void aStaleCommitMapsToConflictThenUpdateSucceeds() {
        EditViewHttpClient a = client();
        a.login("alice", "pw");
        EditViewHttpClient b = client();
        b.login("bob", "pw");

        a.open("va", "lib");
        b.open("vb", "lib"); // both at the old base

        a.dispatch("va", new SetAttribute("b0", "title", "from-A"));
        a.commit("va", "a");

        b.dispatch("vb", new SetAttribute("b0", "pages", "100"));
        assertThrows(CommitRejectedException.class, () -> b.commit("vb", "b")); // 409 mapped back

        assertEquals("MERGED", b.update("vb").outcome());
        ViewSnapshot after = b.commit("vb", "b again");
        assertEquals("from-A", title(after)); // both edits present
    }

    @Test
    void aPeerCommitIsDeliveredToaSubscribedViewOverSse() throws Exception {
        EditViewHttpClient a = client();
        a.login("alice", "pw");
        EditViewHttpClient b = client();
        b.login("bob", "pw");
        a.open("va", "lib");
        b.open("vb", "lib");

        var received = new CopyOnWriteArrayList<SessionEvent>();
        CountDownLatch remote = new CountDownLatch(1);
        try (AutoCloseable sub = b.subscribe("vb", event -> {
            received.add(event);
            if (event.kind() == SessionEvent.Kind.REMOTE_ADVANCED) {
                remote.countDown();
            }
        })) {
            a.dispatch("va", new SetAttribute("b0", "title", "from-A"));
            a.commit("va", "a");

            assertTrue(remote.await(3, TimeUnit.SECONDS), "the peer commit should arrive over SSE");
            assertTrue(received.stream().anyMatch(e -> e.kind() == SessionEvent.Kind.REMOTE_ADVANCED));
        }
    }

    @Test
    void atCapacityTheServerReplies503() {
        // A one-session node: a second client's open is shed with 503 → EditSessionUnavailableException.
        EditViewHttpServer small = new EditViewHttpServer(
                new EditViewProtocol(new EditSessionHost(new ClientEditSessionSdkFactory(), server, 1)), sessions, 0).start();
        try {
            EditViewHttpClient a = new EditViewHttpClient(
                    URI.create("http://localhost:" + small.port()), HttpClient.newHttpClient());
            EditViewHttpClient b = new EditViewHttpClient(
                    URI.create("http://localhost:" + small.port()), HttpClient.newHttpClient());
            a.login("alice", "pw");
            b.login("bob", "pw");
            a.open("v", "lib");
            assertThrows(EditSessionUnavailableException.class, () -> b.open("w", "lib"));
        } finally {
            small.stop();
        }
    }

    @Test
    void anUnknownViewIsRejected() {
        EditViewHttpClient c = client();
        c.login("alice", "pw");
        assertThrows(IllegalArgumentException.class, () -> c.render("ghost"));
    }

    @Test
    void theEditorPageIsServedSelfContainedAndDrivesTheRealRoutes() throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + http.port() + "/")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").contains("text/html"));
        String html = r.body();
        assertTrue(html.contains("Model Editor"), "served the editor page");
        // Self-contained: no external resource is loaded (a strict CSP is also set).
        assertFalse(html.contains("<script src") || html.contains("<link ")
                || html.contains("src=\"http") || html.contains("//cdn"), "must not load external resources");
        assertTrue(r.headers().firstValue("Content-Security-Policy").isPresent(), "a CSP is set");
        // Drift guard: the page must call the routes the server actually exposes.
        for (String route : new String[] {"/login", "/edit/open", "/dispatch", "/commit", "/update",
                "/events", "X-Session-Id"}) {
            assertTrue(html.contains(route), "editor must reference " + route);
        }
    }

    // ---- helpers ---------------------------------------------------------------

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
