package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.RateLimitedException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.protocol.RateLimiter;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Edge rate limiting (spec §14.7): every request is checked at the transport edge, before
 * routing or authentication, keyed by the caller's session (authenticated) or client IP
 * (unauthenticated). Over-limit requests are rejected with {@code 429 →}
 * {@link RateLimitedException}, and one abusive client's budget does not starve another's.
 */
class RateLimitingTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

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
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    /** Starts the server with the given limiter (fixed clock ⇒ the window never rolls). */
    private void startWith(RateLimiter limiter) {
        server = new RepositoryHttpServer(secured, sessions, 0, tls).withRateLimiter(limiter).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    private RepositoryHttpClient loggedInClient() {
        RepositoryHttpClient c = RepositoryHttpClient.https(baseUri, tls);
        c.login("alice", "pw"); // keyed by IP, not the (not-yet-issued) session
        return c;
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void perSessionRequestsAreThrottled() {
        startWith(new RateLimiter(3, 60_000, () -> 0L)); // 3 requests per session per window
        RepositoryHttpClient client = loggedInClient();

        // Three session-keyed requests are allowed...
        client.share("proj", bookProject(), log);            // 1
        client.headOf("proj", Branch.DEFAULT);               // 2
        client.headOf("proj", Branch.DEFAULT);               // 3
        // ...the fourth is rejected at the edge.
        assertThrows(RateLimitedException.class, () -> client.headOf("proj", Branch.DEFAULT));
    }

    @Test
    void oneThrottledClientDoesNotStarveAnother() {
        startWith(new RateLimiter(2, 60_000, () -> 0L)); // 2 per session (and per IP for logins)

        RepositoryHttpClient alice1 = loggedInClient();
        alice1.share("proj", bookProject(), log);            // session1: 1
        alice1.headOf("proj", Branch.DEFAULT);               // session1: 2
        assertThrows(RateLimitedException.class,             // session1: over limit
                () -> alice1.headOf("proj", Branch.DEFAULT));

        // A second client (a distinct session) has its own budget and is unaffected.
        RepositoryHttpClient alice2 = loggedInClient();
        assertDoesNotThrow(() -> alice2.headOf("proj", Branch.DEFAULT));
    }
}
