package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.api.admin.AuditEvent;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * A real client↔server round trip for the JSON/HTTPS transport (spec §3.2, §14.7): a
 * {@link RepositoryHttpClient} drives a {@link RepositoryHttpServer} over genuine TLS (a
 * self-signed cert loaded from a test keystore) against the full secured stack backed by an
 * in-memory store. Nothing is faked — actual sockets, actual TLS handshake, actual JSON.
 */
class RepositoryHttpTransportTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    private SSLContext tls;
    private SessionManager sessions;
    private RepositoryHttpServer server;
    private InMemoryAuditLog audit;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw-alice").addUser("bob", "pw-bob");
        sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());

        audit = new InMemoryAuditLog();
        server = new RepositoryHttpServer(secured, sessions, 0, tls)
                .withAuditLog(audit) // login outcomes are auditable (spec §13.5)
                .start(); // port 0 → ephemeral, TLS on
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient client() {
        return RepositoryHttpClient.https(baseUri, tls);
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void shareCommitCheckoutOverTls() {
        assertEquals("https", baseUri.getScheme());
        RepositoryHttpClient client = client();
        client.login("alice", "pw-alice");

        VersionId base = client.share("proj", bookProject(), log);
        assertEquals(base, client.headOf("proj", Branch.DEFAULT));

        ChangePackage cp = new ChangePackage(
                List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        VersionId v1 = client.commit("proj", Branch.DEFAULT, base, cp, log);

        CheckoutResult checkout = client.checkout("proj", Branch.DEFAULT);
        assertEquals(v1, checkout.version());
        assertEquals("EMF", checkout.project().element(book).getAttribute("title"));

        assertEquals(List.of("trunk"), client.branches("proj"));
        assertEquals(2, client.history("proj", Branch.DEFAULT).size());

        // The HTTP/2-preferring client gracefully falls back to HTTP/1.1 against the JDK provider (no ALPN h2).
        assertEquals(java.net.http.HttpClient.Version.HTTP_1_1, client.httpVersion());
    }

    @Test
    void theSyncTokenOverloadDeduplicatesaRetriedCommitOverHttp() {
        // The 7-arg RepositoryEndpoint overload is the one SynchronizationController drives; it carries the
        // durable per-commit token over the Idempotency-Key header so a retry after a lost response dedups.
        RepositoryHttpClient client = client();
        client.login("alice", "pw-alice");
        VersionId base = client.share("proj", bookProject(), log);

        ChangePackage cp = new ChangePackage(
                List.of(new AttributeOperation(book, "title", null, "EMF")), log);
        CommitToken token = CommitToken.create();

        Version first = client.commit("proj", Branch.DEFAULT, base, cp, log, "alice", token);
        // Retry with the SAME token against the now-stale base: the server dedups to the original version
        // rather than rejecting or appending a duplicate.
        Version retry = client.commit("proj", Branch.DEFAULT, base, cp, log, "alice", token);

        assertEquals(first.id(), retry.id(), "same token → deduplicated over HTTP despite the stale base");
        assertEquals(2, client.history("proj", Branch.DEFAULT).size(), "no duplicate version appended");
    }

    @Test
    void fullOperationTaxonomyRoundTripsOverTheWire() {
        RepositoryHttpClient client = client();
        client.login("alice", "pw-alice");
        VersionId base = client.share("proj", bookProject(), log);

        ModelElement ada = ModelElement.create(author, "Author");
        ada.setAttribute("name", "Ada");
        ada.setAttribute("works", 7); // Integer attribute → exercises typed value over HTTP

        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", null, "EMF"),
                new CreateDeleteOperation(ada, false),
                new SingleReferenceOperation(book, "editor", null, author),
                new MultiReferenceOperation(book, "authors", true, 0, List.of(author)),
                new MReferenceMoveOperation(book, "authors", author, 0, 0),
                new CompositeOperation(List.of(
                        new AttributeOperation(book, "subtitle", null, "v1"),
                        new AttributeOperation(book, "subtitle", "v1", "v2"))));

        VersionId v1 = client.commit("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log);

        // The server stored and returned exactly the operations we sent, decoded to equal objects.
        assertEquals(ops, client.getChanges("proj", base, v1));
    }

    @Test
    void idempotentCommitIsDeDuplicatedOverTheWire() {
        RepositoryHttpClient client = client();
        client.login("alice", "pw-alice");
        VersionId base = client.share("proj", bookProject(), log);

        com.humanfactor.emf.repository.protocol.CommitToken token =
                com.humanfactor.emf.repository.protocol.CommitToken.create();
        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log);

        VersionId first = client.commit("proj", Branch.DEFAULT, base, cp, log, token);
        // Simulate a lost response + retry: same idempotency key, same (now-stale) base.
        VersionId retry = client.commit("proj", Branch.DEFAULT, base, cp, log, token);

        assertEquals(first, retry);                              // exactly-once, no duplicate version
        assertEquals(2, client.history("proj", Branch.DEFAULT).size()); // v0 + one commit only
    }

    @Test
    void serverErrorsMapBackToTheOriginalExceptionTypes() {
        RepositoryHttpClient alice = client();
        alice.login("alice", "pw-alice");
        VersionId base = alice.share("proj", bookProject(), log);

        // 401 — bad credentials rejected by the real auth check.
        assertThrows(AuthenticationException.class, () -> client().login("alice", "wrong"));

        // 403 — bob authenticates but is not authorized on alice's project.
        RepositoryHttpClient bob = client();
        bob.login("bob", "pw-bob");
        assertThrows(AccessDeniedException.class, () -> bob.checkout("proj", Branch.DEFAULT));

        // 409 — a stale optimistic commit is rejected (base moved).
        ChangePackage cp1 = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "A")), log);
        alice.commit("proj", Branch.DEFAULT, base, cp1, log); // advances the head
        ChangePackage cp2 = new ChangePackage(List.of(new AttributeOperation(book, "title", null, "B")), log);
        assertThrows(CommitRejectedException.class, () -> alice.commit("proj", Branch.DEFAULT, base, cp2, log));
    }

    @Test
    void shareRecordsAndReadsBackTheMetamodelId() {
        RepositoryHttpClient client = client();
        client.login("alice", "pw-alice");

        client.share("withmm", bookProject(), log, "http://example.org/library"); // ADR 0008
        assertEquals("http://example.org/library", client.metamodelOf("withmm"));

        client.share("nomm", bookProject(), log); // legacy-style share, no metamodel
        assertNull(client.metamodelOf("nomm"));
    }

    @Test
    void logoutEndsTheServerSession() {
        RepositoryHttpClient client = client();
        client.login("alice", "pw-alice");
        client.share("proj", bookProject(), log); // an authenticated call succeeds
        String token = client.sessionId();

        client.logout();
        assertNull(client.sessionId()); // the client cleared its local token

        // The server invalidated the token too: a fresh client presenting the old session id is rejected.
        RepositoryHttpClient stale = client().useSession(token);
        assertThrows(AuthenticationException.class, () -> stale.history("proj", Branch.DEFAULT));

        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("logout") && e.actor().equals("alice")),
                "logout should be audited under the user");
    }

    @Test
    void loginOutcomesAreAudited() {
        client().login("alice", "pw-alice");                                  // success
        assertThrows(AuthenticationException.class, () -> client().login("alice", "wrong")); // failure

        List<AuditEvent> events = audit.events();
        AuditEvent success = events.stream().filter(e -> e.action().equals("login-success")).findFirst().orElseThrow();
        assertEquals("alice", success.actor());
        assertEquals("alice", success.target());

        AuditEvent failure = events.stream().filter(e -> e.action().equals("login-failure")).findFirst().orElseThrow();
        assertEquals("alice", failure.actor()); // audited under the attempted username, even though it was rejected
        assertTrue(events.stream().noneMatch(e -> e.action().equals("login-locked"))); // no throttle here → no lockout event
    }

    @Test
    void tlsIsEnforced_anUntrustingClientCannotConnect() {
        // A client that does not trust the server's self-signed cert must fail the handshake —
        // proof the server genuinely presents a certificate the client validates.
        RepositoryHttpClient untrusting = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        assertThrows(TransportException.class, () -> untrusting.login("alice", "pw-alice"));
    }
}
