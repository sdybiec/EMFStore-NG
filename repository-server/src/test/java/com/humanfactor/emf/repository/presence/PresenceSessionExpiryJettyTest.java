package com.humanfactor.emf.repository.presence;

import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A presence socket whose session dies is severed</b> — the counterpart of the version-event stream's expiry
 * drop, on the channel that leaks more when it is missed.
 *
 * <p>The two channels lose different things. A stale event stream leaks a version pointer; a stale presence socket
 * goes on publishing <em>this user's name, location and cursor</em> to their colleagues, and goes on showing them
 * as "here", long after they were logged out. Both authorized once at the handshake and never again.
 *
 * <p>Expiry cannot be pushed the way revocation is: {@code SessionManager} expires lazily, so there is no moment at
 * which anything could notify an open socket. The socket re-runs its own handshake gate instead, on the client's
 * heartbeat — which is why the fix is the same shape on both channels and shares
 * {@code ChannelReauthorization}.
 *
 * <p>The authorizer here is a stub whose answer can be changed mid-test, which is what a real
 * {@code SessionManager} does when a TTL passes. The interval is {@code ZERO} so the check runs on every frame and
 * the test never waits on a clock.
 */
class PresenceSessionExpiryJettyTest {

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private JettyHttpServer server;
    private PresenceHub hub;
    private String baseWsUrl;

    /** Flipped to false to simulate the session dying under an open socket. */
    private final AtomicBoolean sessionLive = new AtomicBoolean(true);
    private final AtomicInteger authorizations = new AtomicInteger();

    @BeforeEach
    void startServer() {
        hub = new PresenceHub();
        PresenceAuthorizer authorizer = (sessionId, projectId) -> {
            authorizations.incrementAndGet();
            return sessionLive.get()
                    ? PresenceAuthorizer.Decision.authorized(sessionId)
                    : PresenceAuthorizer.Decision.unauthenticated(); // what an expired session resolves to
        };
        server = new JettyHttpServer(exchange -> { /* JSON path unused */ }, 0)
                .withPresence(hub, authorizer, Duration.ofSeconds(60), Set.of(),
                        StreamTicketResolver.NONE, Duration.ZERO) // re-check every frame
                .start();
        baseWsUrl = "ws://localhost:" + server.port() + "/presence/";
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aSocketWhoseSessionExpiresIsSeveredOnItsNextHeartbeat() throws Exception {
        Client ana = connect("P", "ana");
        ana.announce("na");
        assertTrue(hub.snapshot("P").stream().anyMatch(p -> p.username().equals("ana")),
                "ana is present while her session is good");

        sessionLive.set(false); // her session expires — nothing is notified, because nothing can be

        ana.ping(); // the heartbeat she would send anyway
        assertTrue(ana.awaitClose(), "the socket must be severed rather than left publishing her presence");

        assertTrue(hub.snapshot("P").stream().noneMatch(p -> p.username().equals("ana")),
                "and her peers stop seeing her: the hub is left before the socket is closed");
    }

    /** A live session keeps its socket, however many times the gate is re-run. */
    @Test
    void aLiveSessionSurvivesRepeatedReauthorization() throws Exception {
        Client ana = connect("P", "ana");
        ana.announce("na");

        for (int i = 0; i < 5; i++) {
            ana.ping();
        }

        assertTrue(authorizations.get() > 5, "the gate really is being re-run, not skipped");
        assertTrue(hub.snapshot("P").stream().anyMatch(p -> p.username().equals("ana")),
                "and a live session is unaffected by any number of re-checks");
    }

    // ---- harness ------------------------------------------------------------------------------------------------

    private Client connect(String projectId, String sessionToken) {
        return new Client(projectId, sessionToken);
    }

    private final class Client {
        private final WebSocket socket;
        private final CountDownLatch closed = new CountDownLatch(1);

        Client(String projectId, String sessionToken) {
            WebSocket.Listener listener = new WebSocket.Listener() {
                @Override
                public void onOpen(WebSocket webSocket) {
                    webSocket.request(Long.MAX_VALUE);
                }

                @Override
                public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                    closed.countDown();
                    return null;
                }

                @Override
                public void onError(WebSocket webSocket, Throwable error) {
                    closed.countDown(); // a severed socket may surface either way
                }
            };
            this.socket = HttpClient.newHttpClient().newWebSocketBuilder()
                    .header("X-Session-Id", sessionToken)
                    .buildAsync(URI.create(baseWsUrl + projectId), listener)
                    .join();
        }

        void announce(String node) {
            socket.sendText(Json.write(Json.obj(
                    "t", "announce", "node", node, "since", Instant.now().toString())), true).join();
            settle();
        }

        void ping() {
            try {
                socket.sendText(Json.write(Json.obj("t", "ping")), true).join();
            } catch (RuntimeException alreadyClosed) {
                // severing the socket mid-send is one of the outcomes under test
            }
            settle();
        }

        boolean awaitClose() throws InterruptedException {
            return closed.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
        }

        /**
         * The server processes a frame on its own thread, so give it a bounded moment to do so. Bounded and
         * condition-free on purpose: every assertion that matters is either a hub snapshot read after this, or a
         * latch with its own timeout.
         */
        private void settle() {
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
