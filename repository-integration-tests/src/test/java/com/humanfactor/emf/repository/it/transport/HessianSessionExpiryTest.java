package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.SessionScopedRepository;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * A session expires on the Hessian port as it does on the JSON one, and a client can be told how to recover.
 *
 * <p>Two questions, and only one of them was a coverage gap. That an expired session is <em>refused</em> follows
 * from the port fronting the guarded service — worth observing rather than inferring, on each of the four
 * routes, since a route is a separate mount and "the port refuses" is a claim about every mount. That an expired
 * session can be <em>recovered from</em> was not a gap in tests but in the client: sessions expire after thirty
 * minutes by default, so a long-lived Hessian client worked until the TTL and then failed every call forever,
 * while a JSON client on the same node re-logged in and retried by itself. Nobody decided that; the JSON client
 * grew the feature and this one did not exist yet.
 *
 * <p>The recovery is driven by a caller-supplied session source rather than credentials, because this binding
 * deliberately cannot log in — {@code login} carries the throttle and the password-hashing cost and lives on the
 * JSON port. Time is injected rather than waited for: a test that slept out a real TTL would be a thirty-minute
 * test, and one that shortened the TTL to milliseconds would be racing it.
 */
class HessianSessionExpiryTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");
    private static final long TTL_MILLIS = 30 * 60 * 1000L;

    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final AtomicInteger logins = new AtomicInteger();

    private JettyHessianServer server;
    private SessionManager sessions;
    private VellumHessianClient vellum;
    private VersionId base;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users, TTL_MILLIS, clock::get);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new JettyHessianServer(
                SessionScopedRepository.resolver(secured), EmbeddedServerPolicy.none(), 0).start();

        vellum = new VellumHessianClient(URI.create("http://localhost:" + server.port())).useSession(login());
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(BOOK, "Book"));
        base = vellum.projects().share("proj", seed, LOG, null, null, null).id();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    /** Every route refuses once the session has aged out — each is its own mount, so each is its own claim. */
    @Test
    void everyRouteRefusesAnExpiredSessionWithoutARefresher() {
        expire();

        assertThrows(AuthenticationException.class, () -> vellum.sync().headOf("proj", Branch.DEFAULT));
        assertThrows(AuthenticationException.class, () -> vellum.projects().listProjects());
        assertThrows(AuthenticationException.class, () -> vellum.metamodels().catalogNsUris());
        assertThrows(AuthenticationException.class, () -> vellum.checkout("proj"),
                "the checkout stream reports an expired session as one, not as a broken stream");
    }

    /** ...and with a refresher, every route recovers by itself. */
    @Test
    void everyRouteRecoversTransparentlyWithARefresher() {
        vellum.withSessionRefresh(this::login);

        expire();
        assertEquals(base, vellum.sync().headOf("proj", Branch.DEFAULT), "sync recovered");

        expire();
        assertEquals(List.of("proj"), vellum.projects().listProjects(), "the management route recovered");

        expire();
        assertEquals(List.of(), vellum.metamodels().catalogNsUris(), "the metamodel route recovered");

        expire();
        assertEquals(base, vellum.checkout("proj").version(), "the checkout stream recovered");
    }

    /** A commit — the call that must not be lost to an expiry — survives and lands. */
    @Test
    void aCommitAcrossAnExpiryLandsExactlyOnce() {
        vellum.withSessionRefresh(this::login);
        expire();

        Version committed = vellum.sync().commit("proj", Branch.DEFAULT, base, ops(2), LOG, null);
        assertNotEquals(base, committed.id());
        assertEquals(committed.id(), vellum.sync().headOf("proj", Branch.DEFAULT),
                "the retried commit is the head — it was applied once, not twice");
        assertEquals(2, logins.get(), "one login at setup, one to recover — the retry did not loop");
    }

    /**
     * A refresher that cannot produce a session leaves the caller's own error standing.
     *
     * <p>The distinction matters to whoever reads the failure: "your session expired" is actionable, while a
     * re-login's own failure reported in its place sends them to look at the wrong thing.
     */
    @Test
    void aRefresherThatFailsLeavesTheOriginalExpiryError() {
        AtomicInteger attempts = new AtomicInteger();
        vellum.withSessionRefresh(() -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("the credential store is unreachable");
        });
        expire();

        AuthenticationException surfaced = assertThrows(AuthenticationException.class,
                () -> vellum.sync().headOf("proj", Branch.DEFAULT));
        assertTrue(surfaced.getMessage().contains("expired"), surfaced.getMessage());
        assertEquals(1, attempts.get(), "it tried once and gave up rather than spinning");
    }

    /** A live session is not refreshed: recovery is for expiry, not something every call pays for. */
    @Test
    void aValidSessionIsNeverRefreshed() {
        vellum.withSessionRefresh(this::login);

        assertEquals(base, vellum.sync().headOf("proj", Branch.DEFAULT));
        assertEquals(List.of("proj"), vellum.projects().listProjects());
        assertEquals(1, logins.get(), "only the login from setUp — nothing re-authenticated");
    }

    // ---- helpers ---------------------------------------------------------------

    /** Ages the clock past the TTL, so the server rejects the session the client is holding. */
    private void expire() {
        clock.addAndGet(TTL_MILLIS + 1);
    }

    private String login() {
        logins.incrementAndGet();
        return sessions.login(new Credentials("alice", "pw")).id().value();
    }

    private static ChangePackage ops(int count) {
        List<AbstractOperation> list = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(BOOK, "title", null, "v" + i));
        }
        return new ChangePackage(list, LOG);
    }
}
