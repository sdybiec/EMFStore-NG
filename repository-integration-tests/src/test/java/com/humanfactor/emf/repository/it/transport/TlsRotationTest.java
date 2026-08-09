package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.resilience.ReloadableSslContext;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Exercises {@link ReloadableSslContext} behind a live HTTPS server (production-readiness PROD-12): the
 * server serves over TLS, an operator rotates the certificate context with {@code reload}, and the server
 * keeps serving on the new context with no restart.
 */
class TlsRotationTest {

    private SSLContext tls;
    private ReloadableSslContext reloadable;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        reloadable = new ReloadableSslContext(tls);

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw-alice");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());

        server = new RepositoryHttpServer(secured, sessions, 0, reloadable, 0).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void servesOverTlsBeforeAndAfterACertRotation() {
        RepositoryHttpClient before = RepositoryHttpClient.https(baseUri, tls);
        before.login("alice", "pw-alice"); // TLS handshake succeeds on the original context

        // Operator rotates the certificate: load a fresh context and swap it in — no restart.
        SSLContext rotated = Tls.fromKeyStore(
                pathOf("/transport/vellum-test.p12"), "changeit".toCharArray());
        assertNotSame(tls, rotated);
        reloadable.reload(rotated);
        assertSame(rotated, reloadable.current());

        // New connections still handshake and the server still works after the rotation.
        RepositoryHttpClient after = RepositoryHttpClient.https(baseUri, rotated);
        after.login("alice", "pw-alice");
        com.humanfactor.emf.repository.model.InMemoryProject p = new com.humanfactor.emf.repository.model.InMemoryProject();
        p.addElement(com.humanfactor.emf.repository.model.ModelElement.create(
                com.humanfactor.emf.repository.model.ModelElementId.fromString("x"), "T"));
        var base = after.share("proj", p,
                new com.humanfactor.emf.repository.change.LogMessage("alice", java.time.Instant.EPOCH, "seed"));
        assertEquals(base, after.headOf("proj", com.humanfactor.emf.repository.version.Branch.DEFAULT));
    }

    private Path pathOf(String resource) {
        try {
            return Path.of(getClass().getResource(resource).toURI());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
