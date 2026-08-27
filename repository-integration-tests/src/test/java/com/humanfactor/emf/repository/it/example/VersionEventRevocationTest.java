package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A revoked reader's live version-event stream is severed</b> — phase 4 of
 * {@code docs/design/realtime-pubsub-notifications.md}, and the SSE counterpart of the presence channel's
 * READ-revocation socket drop.
 *
 * <p>Before this, {@code GET /projects/{id}/events} authorized READ once, at connect, and then never re-checked:
 * a reader whose grant was revoked went on receiving "the project advanced to vM" pointers for as long as it held
 * the connection open. What leaked was a pointer rather than content — the pull path stayed correctly gated — but
 * a channel outliving the grant that opened it is the wrong shape, and presence had already established the right
 * one. This test is the one that fails without the drop.
 *
 * <p><b>Why one hook is enough.</b> Roles are totally ordered ({@code ADMIN ⊇ WRITER ⊇ READER}), so every grant a
 * user can hold implies READ and no {@code grantRole} can take READ away. Only {@code revokeRole} can, which is
 * why hanging the drop off the revocation listener covers the condition rather than sampling it.
 *
 * <p>Events are published straight onto the {@link InMemoryNotificationTransport} the server is wired to, which is
 * the same object {@code RepositoryService.commit} publishes to — so from the stream's side this is the production
 * path, without a change package to build.
 */
class VersionEventRevocationTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");
    private static final Duration PATIENCE = Duration.ofSeconds(10);
    private static final long SESSION_TTL_MILLIS = 30 * 60 * 1000L;

    private final java.util.concurrent.atomic.AtomicLong clock =
            new java.util.concurrent.atomic.AtomicLong(1_000_000);
    private SessionManager sessions;
    private InMemoryNotificationTransport bus;
    private RepositoryHttpServer server;
    private HttpClient http;
    private URI base;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        // A driven clock and a short TTL, so session expiry is a jump rather than a wait.
        sessions = new SessionManager(users, SESSION_TTL_MILLIS, clock::get);
        bus = new InMemoryNotificationTransport();
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus),
                sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0)
                .withWorkerThreads(8)     // a held-open stream must not starve the rest
                .withNotifications(bus)
                .withStreamReauthorizationInterval(Duration.ZERO) // re-check every tick, so the test never waits
                .start();
        http = HttpClient.newHttpClient();
        base = URI.create("http://localhost:" + server.port());

        RepositoryHttpClient alice = clientFor("alice");
        alice.share("P", new InMemoryProject(), LOG); // alice → ADMIN
        alice.grantRole("P", "bob", Role.READER);     // bob may now read, and may now subscribe
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void revokingReadSeversTheReaderSLiveStreamAndTheReconnectIsDenied() throws Exception {
        Stream bobs = openStream("bob");
        assertEquals(200, bobs.status, "bob holds READ, so the stream opens");
        assertEquals(": connected", bobs.take(), "the stream announces itself before anything else");

        // Live: an event reaches him. Without this the revocation assertion below would prove nothing, since a
        // stream that never delivered anything is trivially "not delivering".
        bus.publish(new VersionEvent("P", "default", new VersionId("v1")));
        assertTrue(bobs.take().startsWith("data: "), "a subscribed reader receives the version pointer");

        // Revoke, from the owner, over the real HTTP ACL route.
        clientFor("alice").revokeRole("P", "bob");

        // The drop is prompt: it does not wait out the 20-second heartbeat.
        assertEquals("event: revoked", bobs.take(), "the stream tells him why it is ending");
        assertTrue(bobs.take().contains("read access revoked"), "and says so in the frame's data");
        assertNull(bobs.takeOrNull(), "then the stream ends rather than going quiet");

        // And it sticks: reconnecting re-runs the READ gate and is refused.
        assertEquals(403, openStream("bob").status, "a revoked reader cannot re-subscribe");
    }

    /** A reader who never lost READ keeps its stream — the drop must find one user, not clear the project. */
    @Test
    void revokingOneReaderLeavesAnotherSStreamUntouched() throws Exception {
        RepositoryHttpClient alice = clientFor("alice");
        Stream bobs = openStream("bob");
        assertEquals(": connected", bobs.take());

        alice.grantRole("P", "alice", Role.ADMIN); // alice already an admin; harmless, keeps the grant map explicit
        Stream alices = openStream("alice");
        assertEquals(": connected", alices.take());

        alice.revokeRole("P", "bob");
        assertEquals("event: revoked", bobs.take(), "bob's stream ends");

        bus.publish(new VersionEvent("P", "default", new VersionId("v2")));
        assertTrue(alices.take().startsWith("data: "), "alice's stream is unaffected and still delivering");
    }

    /**
     * <b>An expired session's stream is dropped too</b> — the condition no event can announce.
     * {@code SessionManager} expires lazily, so nothing exists to push; the stream re-runs its own admission check
     * instead, and finds the session dead. Time is driven, so this is a jump rather than a wait.
     */
    @Test
    void anExpiredSessionSStreamIsDroppedOnTheNextTick() throws Exception {
        Stream bobs = openStream("bob");
        assertEquals(200, bobs.status);
        assertEquals(": connected", bobs.take());

        bus.publish(new VersionEvent("P", "default", new VersionId("v1")));
        assertTrue(bobs.take().startsWith("data: "), "live while the session is good");

        clock.addAndGet(SESSION_TTL_MILLIS + 1); // bob's session is now past its TTL

        // Any tick will do; an event is the prompt one. The stream must not deliver it.
        bus.publish(new VersionEvent("P", "default", new VersionId("v2")));
        assertEquals("event: expired", bobs.take(), "the stream ends rather than serving a dead session");
        assertTrue(bobs.take().contains("session no longer valid"));
        assertNull(bobs.takeOrNull(), "and then it closes");
    }

    /** Logging out is the same condition arriving deliberately, and must behave identically. */
    @Test
    void loggingOutDropsTheStream() throws Exception {
        String bobSession = sessionFor("bob");
        Stream bobs = openStreamWith(bobSession);
        assertEquals(": connected", bobs.take());

        sessions.logout(new com.humanfactor.emf.repository.security.SessionId(bobSession));

        bus.publish(new VersionEvent("P", "default", new VersionId("v2")));
        assertEquals("event: expired", bobs.take(), "a logged-out session cannot keep a stream");
    }

    // ---- harness ------------------------------------------------------------------------------------------------

    private RepositoryHttpClient clientFor(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
    }

    private String sessionFor(String user) {
        return sessions.login(new Credentials(user, "pw")).id().value();
    }

    /** Opens the SSE stream and pumps its non-blank lines into a queue, so assertions are bounded waits. */
    private Stream openStream(String user) throws Exception {
        return openStreamWith(sessionFor(user));
    }

    private Stream openStreamWith(String sessionId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(base.resolve("/projects/P/events"))
                .header("X-Session-Id", sessionId)
                .header("Accept", "text/event-stream")
                .GET()
                .build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        return new Stream(response);
    }

    /** One open SSE connection, read on its own thread. */
    private static final class Stream {
        final int status;
        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        private static final String END = "\u0000end";

        Stream(HttpResponse<InputStream> response) {
            this.status = response.statusCode();
            Thread pump = new Thread(() -> {
                try (BufferedReader reader =
                             new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.isBlank()) {
                            lines.add(line);
                        }
                    }
                } catch (Exception closed) {
                    // the server severed the stream — that is one of the outcomes under test
                } finally {
                    lines.add(END);
                }
            }, "sse-reader");
            pump.setDaemon(true);
            pump.start();
        }

        /** The next line, failing rather than hanging if the stream ends or stalls. */
        String take() throws InterruptedException {
            String line = lines.poll(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
            assertNotNull(line, "the stream produced nothing within " + PATIENCE);
            assertTrue(!END.equals(line), "the stream ended before producing the expected line");
            return line;
        }

        /** The next line, or {@code null} if the stream ended — how "and then it closed" is asserted. */
        String takeOrNull() throws InterruptedException {
            String line = lines.poll(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
            assertNotNull(line, "the stream neither delivered nor ended within " + PATIENCE);
            return END.equals(line) ? null : line;
        }
    }

    private static void assertNull(Object actual, String message) {
        org.junit.jupiter.api.Assertions.assertNull(actual, message);
    }
}
