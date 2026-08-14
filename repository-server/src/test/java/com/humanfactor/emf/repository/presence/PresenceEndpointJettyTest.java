package com.humanfactor.emf.repository.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Integration coverage of the presence WebSocket endpoint on a real Jetty host (design note
 * {@code presence-websocket-channel.md}), driven by two JDK {@link WebSocket} clients — the "can't be a headless unit
 * test" phase. It pins the whole path end-to-end: the READ-gated handshake, the {@link PresenceHub} fan-out, and the
 * wire agreeing with what a client would send/parse. Mirrors {@code RealtimeSyncOverJettyTest}/{@code AdminSsePushTest}.
 */
class PresenceEndpointJettyTest {

    private JettyHttpServer server;
    private PresenceHub hub;
    private String baseWsUrl;

    /**
     * Stub authorizer: a "&lt;user&gt;-token" session grants READ as &lt;user&gt; (AUTHORIZED); a missing or "expired"
     * session is UNAUTHENTICATED (401); anything else is a valid session without READ — DENIED (403).
     */
    private static PresenceAuthorizer.Decision authorize(String sessionId, String projectId) {
        if (sessionId == null || sessionId.equals("expired")) {
            return PresenceAuthorizer.Decision.unauthenticated();
        }
        if (sessionId.endsWith("-token")) {
            return PresenceAuthorizer.Decision.authorized(
                    sessionId.substring(0, sessionId.length() - "-token".length()));
        }
        return PresenceAuthorizer.Decision.denied();
    }

    @BeforeEach
    void startServer() {
        hub = new PresenceHub(); // real wall-clock TTL (30s) — far longer than the test
        server = new JettyHttpServer(exchange -> { /* JSON path unused by presence */ }, 0)
                .withPresence(hub, PresenceEndpointJettyTest::authorize)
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
    void twoAuthorizedClientsSeeEachOther() throws Exception {
        Client ana = connect("P", "ana-token");
        ana.announce("na");
        Client bob = connect("P", "bob-token");
        bob.announce("nb");

        assertEquals(List.of("ana", "bob"), ana.awaitPeers("ana", "bob"));
        assertEquals(List.of("ana", "bob"), bob.awaitPeers("ana", "bob"));

        ana.close();
        bob.close();
    }

    @Test
    void closingAConnectionDropsThePeerForEveryoneElse() throws Exception {
        Client ana = connect("P", "ana-token");
        ana.announce("na");
        Client bob = connect("P", "bob-token");
        bob.announce("nb");
        bob.awaitPeers("ana", "bob");

        ana.close();
        assertEquals(List.of("bob"), bob.awaitPeers("bob"));
        bob.close();
    }

    @Test
    void presenceIsScopedPerProject() throws Exception {
        Client anaInP = connect("P", "ana-token");
        anaInP.announce("na");
        Client bobInQ = connect("Q", "bob-token");
        bobInQ.announce("nb");

        assertEquals(List.of("bob"), bobInQ.awaitPeers("bob"), "Q only sees Q's peers");
        anaInP.close();
        bobInQ.close();
    }

    @Test
    void revokingReadSeversTheSocketAndDropsThePeer() throws Exception {
        Client ana = connect("P", "ana-token");
        ana.announce("na");
        Client bob = connect("P", "bob-token");
        bob.announce("nb");
        bob.awaitPeers("ana", "bob");

        hub.disconnect("P", "ana"); // the ACL revocation hook would call this

        assertEquals(1008, ana.awaitClosed(), "the revoked socket is severed with a policy-violation close");
        assertEquals(List.of("bob"), bob.awaitPeers("bob"), "the revoked peer disappears for everyone else");
        bob.close();
    }

    @Test
    void aDeniedReadHandshakeReturns403() {
        assertEquals(403, handshakeStatus("P", "no-read-session"),
                "a valid session without READ is a 403 the client must not retry");
    }

    @Test
    void anUnauthenticatedHandshakeReturns401() {
        assertEquals(401, handshakeStatus("P", "expired"),
                "no/expired session is a 401 the client re-authenticates and retries");
    }

    /** Attempt a handshake and return the HTTP status the server rejected it with. */
    private int handshakeStatus(String projectId, String sessionToken) {
        CompletionException thrown = assertThrows(CompletionException.class, () -> connect(projectId, sessionToken));
        Throwable cause = thrown.getCause();
        assertTrue(cause instanceof java.net.http.WebSocketHandshakeException,
                "expected a handshake rejection but got " + cause);
        return ((java.net.http.WebSocketHandshakeException) cause).getResponse().statusCode();
    }

    private Client connect(String projectId, String sessionToken) {
        return new Client(projectId, sessionToken);
    }

    /** A JDK-WebSocket presence client: announces a node and collects the server's {@code present} snapshots. */
    private final class Client {
        private final WebSocket socket;
        private final LinkedBlockingQueue<List<String>> snapshots = new LinkedBlockingQueue<>();
        private final java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
        private volatile int closeStatus = -1;

        Client(String projectId, String sessionToken) {
            HttpClient http = HttpClient.newHttpClient();
            WebSocket.Listener listener = new WebSocket.Listener() {
                private final StringBuilder buffer = new StringBuilder();

                @Override
                public void onOpen(WebSocket webSocket) {
                    webSocket.request(Long.MAX_VALUE); // demand every message without re-requesting
                }

                @Override
                public java.util.concurrent.CompletionStage<?> onText(WebSocket webSocket, CharSequence data,
                        boolean last) {
                    buffer.append(data);
                    if (last) {
                        snapshots.add(usersOf(buffer.toString()));
                        buffer.setLength(0);
                    }
                    return null;
                }

                @Override
                public java.util.concurrent.CompletionStage<?> onClose(WebSocket webSocket, int statusCode,
                        String reason) {
                    closeStatus = statusCode;
                    closed.countDown();
                    return null;
                }
            };
            this.socket = http.newWebSocketBuilder()
                    .header("X-Session-Id", sessionToken)
                    .buildAsync(URI.create(baseWsUrl + projectId), listener)
                    .join(); // throws CompletionException on a rejected (403) handshake
        }

        void announce(String node) {
            socket.sendText(Json.write(Json.obj(
                    "t", "announce", "node", node, "since", Instant.now().toString())), true).join();
        }

        /** Wait until a received {@code present} snapshot has exactly {@code expected} users (sorted). */
        List<String> awaitPeers(String... expected) throws InterruptedException {
            List<String> want = List.of(expected);
            AtomicReference<List<String>> lastSeen = new AtomicReference<>(List.of());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                List<String> snapshot = snapshots.poll(5, TimeUnit.SECONDS);
                if (snapshot != null) {
                    lastSeen.set(snapshot);
                    if (snapshot.equals(want)) {
                        return snapshot;
                    }
                }
            }
            throw new AssertionError("expected peers " + want + " but last saw " + lastSeen.get());
        }

        /** Wait until the server closed this socket, returning the close status code (or -1 on timeout). */
        int awaitClosed() throws InterruptedException {
            return closed.await(5, TimeUnit.SECONDS) ? closeStatus : -1;
        }

        void close() {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> usersOf(String presentFrameJson) {
        Map<String, Object> m = Json.parseObject(presentFrameJson);
        if (!"present".equals(m.get("t"))) {
            return List.of();
        }
        List<Object> peers = (List<Object>) m.get("peers");
        return peers.stream().map(p -> (String) ((Map<String, Object>) p).get("user")).sorted().toList();
    }
}
