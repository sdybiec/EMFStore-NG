package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.protocol.RateLimiter;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.commit.InMemoryCommitTokenStore;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.http.RateLimitedException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tutorial's request-hardening story (spec §14.3, §14.7): the server survives a lossy, noisy network.
 * <b>Idempotent commit</b> — a client stamps its commit with a {@link CommitToken}, so a retry after a lost
 * response returns the <em>original</em> version instead of appending a duplicate (exactly-once). <b>Edge
 * rate limiting</b> — every request is checked at the transport edge before routing or authentication, so an
 * abusive client is throttled (HTTP&nbsp;429 → {@link RateLimitedException}) and stops hammering the
 * repository.
 */
class RateLimitAndIdempotentCommitSyncTest {

    private static final String PROJECT = "gutenberg";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private SSLContext tls;
    private SessionManager sessions;
    private SecuredRepositoryService secured;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        secured = new SecuredRepositoryService(rs, sessions, acl);
        rs.share(PROJECT, library(), log);      // seed the library so reads have something to return
        acl.grantOwner(PROJECT, "alice");
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aRetriedCommitWithTheSameTokenIsExactlyOnce() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withCommitTokenStore(new InMemoryCommitTokenStore());
        Version v0 = service.share(PROJECT, library(), log);

        // The client stamps its commit; the response is lost, so it retries the identical request.
        CommitToken token = new CommitToken("client-request-42");
        Version first = service.commit(PROJECT, Branch.DEFAULT, v0.id(), retitle("annotated"), log, null, token);
        Version retry = service.commit(PROJECT, Branch.DEFAULT, v0.id(), retitle("annotated"), log, null, token);

        // Exactly-once: the retry returns the original version — the head short-circuits on the known token,
        // even though its base (v0) is now stale — and no duplicate version was appended.
        assertEquals(first.id(), retry.id());
        assertEquals(2, service.getHistory(PROJECT, Branch.DEFAULT).size()); // v0 + one commit only

        // A genuinely new request (a fresh token) advances the head as normal.
        Version second = service.commit(PROJECT, Branch.DEFAULT, first.id(), retitle("2nd ed."), log, null,
                new CommitToken("client-request-43"));
        assertNotEquals(first.id(), second.id());
        assertEquals(3, service.getHistory(PROJECT, Branch.DEFAULT).size());
    }

    @Test
    void anAbusiveClientIsThrottledAtTheEdgeThenServedAgainWhenTheWindowRolls() {
        AtomicLong now = new AtomicLong(0);
        server = new RepositoryHttpServer(secured, sessions, 0, tls)
                .withRateLimiter(new RateLimiter(3, 1_000, now::get)) // 3 requests per 1s window, per caller
                .start();
        baseUri = URI.create("https://localhost:" + server.port());

        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw"); // keyed by IP (no session yet); the reads below are keyed by the session

        // Three authenticated reads fit the session's window; the fourth is throttled at the edge.
        assertDoesNotThrow(() -> client.headOf(PROJECT, Branch.DEFAULT));
        assertDoesNotThrow(() -> client.headOf(PROJECT, Branch.DEFAULT));
        assertDoesNotThrow(() -> client.headOf(PROJECT, Branch.DEFAULT));
        assertThrows(RateLimitedException.class, () -> client.headOf(PROJECT, Branch.DEFAULT));

        // Once the fixed window rolls over, the client is served again.
        now.set(1_500);
        assertDoesNotThrow(() -> client.headOf(PROJECT, Branch.DEFAULT));
    }

    // ---- helpers ---------------------------------------------------------------

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }
}
