package com.humanfactor.emf.repository.it.example;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypes;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ADR 0014 phase 5: a <b>non-EMF</b> family rides the content-type seam. A family whose handler has no downloadable
 * backing schema ({@code backingArtifact} empty) is the modelled replacement for "seam unbound → skip": checkout
 * consults the handler, finds the project already resolvable, and fetches nothing — proving the checkout flow is
 * family-neutral, with no EMF involvement at all.
 */
class NonEmfContentTypeCheckoutOverHttpTest {

    private static final String SCHEME = "demo";
    private static final String CONTENT_TYPE = "demo:acme/order; v=3";
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;
    private final AtomicInteger resolveChecks = new AtomicInteger();
    private final AtomicInteger registrations = new AtomicInteger();
    private boolean resolvable;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();

        // A no-backing handler for a non-EMF scheme: nothing to download; resolvability is the family's own business.
        ContentTypes.bind(new ContentTypeHandler() {
            @Override public String scheme() {
                return SCHEME;
            }
            @Override public boolean isResolvable(ContentType contentType) {
                resolveChecks.incrementAndGet();
                return resolvable;
            }
            @Override public Optional<byte[]> backingArtifact(ContentType contentType) {
                return Optional.empty(); // EMF-free family: no downloadable schema
            }
            @Override public String distributionKey(ContentType contentType) {
                return contentType.identifier();
            }
            @Override public void register(ContentType contentType, byte[] artifact) {
                registrations.incrementAndGet();
            }
        });
    }

    @AfterEach
    void stop() {
        ContentTypes.unbind(SCHEME);
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void checkoutRoutesANonEmfFamilyThroughTheSeamAndShortCircuitsWhenResolvable() {
        resolvable = true; // the family can already interpret its own models
        RepositoryHttpClient alice = login();
        alice.share("orders", new InMemoryProject(), LOG, null, CONTENT_TYPE);

        WorkspaceActions.ensureMetamodel(alice, "orders");

        assertTrue(resolveChecks.get() >= 1, "checkout consulted the non-EMF handler (the neutral path was taken)");
        assertEquals(0, registrations.get(), "already resolvable ⇒ nothing fetched or registered");
    }

    @Test
    void checkoutIsBestEffortWhenANonEmfFamilyHasNoBackingArtifact() {
        resolvable = false; // not resolvable, and the handler has nothing to download
        RepositoryHttpClient alice = login();
        alice.share("orders", new InMemoryProject(), LOG, null, CONTENT_TYPE);

        // Must not throw and must not fall through to EMF: no backing artifact means there is simply nothing to do.
        WorkspaceActions.ensureMetamodel(alice, "orders");

        assertTrue(resolveChecks.get() >= 1, "the handler was consulted");
        assertEquals(0, registrations.get(), "no backing artifact ⇒ nothing registered; checkout still lands");
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }
}
