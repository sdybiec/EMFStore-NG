package com.humanfactor.emf.repository.speculation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.presence.PresenceAuthorizer;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Integration coverage of the speculation WebSocket endpoint on a real Jetty host (offline-client spec §10.6), driven
 * by JDK {@link WebSocket} clients — the part that cannot be a headless unit test. It pins the READ-gated handshake,
 * the {@link SpeculationHub} fan-out over a real socket, and the two server-side refusals.
 *
 * <p>The refusal tests are the ones worth having here rather than at the hub: the cap is checked against the raw
 * inbound text, which only exists once a socket has delivered a frame, and the point of the cap is what the
 * <em>peers</em> are told when it fires.
 */
class SpeculationEndpointJettyTest {

    private JettyHttpServer server;
    private SpeculationHub hub;
    private String baseWsUrl;

    /** Same stub shape as the presence endpoint test: "&lt;user&gt;-token" ⇒ READ as &lt;user&gt;. */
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
        hub = new SpeculationHub();
        server = new JettyHttpServer(exchange -> { /* JSON path unused here */ }, 0)
                .withSpeculation(hub, SpeculationEndpointJettyTest::authorize)
                .start();
        baseWsUrl = "ws://localhost:" + server.port() + "/speculation/";
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void a_peers_uncommitted_operations_reach_the_other_editor() throws Exception {
        Client bob = connect("P", "bob-token");
        Client ana = connect("P", "ana-token");

        ana.speculate(1, "Dune");
        ana.speculate(2, "Dune Messiah");

        assertEquals("ana#1", bob.awaitFrame());
        assertEquals("ana#2", bob.awaitFrame());

        ana.close();
        bob.close();
    }

    @Test
    void the_sender_never_receives_its_own_speculation() throws Exception {
        Client ana = connect("P", "ana-token");
        Client bob = connect("P", "bob-token");

        ana.speculate(1, "Dune");
        assertEquals("ana#1", bob.awaitFrame());
        assertEquals(null, ana.pollFrame(), "ana is not sent her own edit back");

        ana.close();
        bob.close();
    }

    @Test
    void speculation_is_scoped_per_project() throws Exception {
        Client anaInP = connect("P", "ana-token");
        Client bobInQ = connect("Q", "bob-token");

        anaInP.speculate(1, "Dune");

        assertEquals(null, bobInQ.pollFrame(), "Q hears nothing about P's edits");
        anaInP.close();
        bobInQ.close();
    }

    @Test
    void an_abandon_reaches_the_peers() throws Exception {
        Client bob = connect("P", "bob-token");
        Client ana = connect("P", "ana-token");
        ana.speculate(1, "Dune");
        bob.awaitFrame();

        ana.abandon();

        assertEquals("abandoned:ana", bob.awaitFrame());
        ana.close();
        bob.close();
    }

    /**
     * A closed socket abandons on the editor's behalf — the crash case, over a real socket.
     *
     * <p>There is no TTL on this channel (the hub stores no peer's edit, so there is nothing to expire), which makes
     * the close the only thing that can end a dead editor's preview.
     */
    @Test
    void a_closed_socket_drops_the_preview_for_everyone_else() throws Exception {
        Client bob = connect("P", "bob-token");
        Client ana = connect("P", "ana-token");
        ana.speculate(1, "Dune");
        bob.awaitFrame();

        ana.close();

        assertEquals("abandoned:ana", bob.awaitFrame());
        bob.close();
    }

    /**
     * An oversize frame is refused, and the refusal is <b>announced</b> rather than swallowed.
     *
     * <p>This is the behaviour that distinguishes this channel from presence. Dropping a presence snapshot is free
     * because the next one is absolute; dropping a speculative increment silently would leave every peer showing a
     * preview one frame behind forever. So the peers get {@code abandoned} and start again from clean.
     */
    @Test
    void an_oversize_frame_is_refused_and_the_peers_are_told() throws Exception {
        Client bob = connect("P", "bob-token");
        Client ana = connect("P", "ana-token");
        ana.speculate(1, "Dune");
        assertEquals("ana#1", bob.awaitFrame());

        ana.speculateRaw(oversizeFrame(2));

        assertEquals("abandoned:ana", bob.awaitFrame(),
                "the peers must not be left previewing an edit whose next frame the server threw away");
        ana.close();
        bob.close();
    }

    /** A malformed frame is refused the same way, for the same reason. */
    @Test
    void a_malformed_frame_is_refused_and_the_peers_are_told() throws Exception {
        Client bob = connect("P", "bob-token");
        Client ana = connect("P", "ana-token");
        ana.speculate(1, "Dune");
        assertEquals("ana#1", bob.awaitFrame());

        ana.speculateRaw("{\"t\":\"speculate\",\"seq\":2,\"ops\":\"not-an-array\"}");

        assertEquals("abandoned:ana", bob.awaitFrame());
        ana.close();
        bob.close();
    }

    @Test
    void revoking_read_severs_the_socket_and_drops_the_preview() throws Exception {
        Client bob = connect("P", "bob-token");
        Client ana = connect("P", "ana-token");
        ana.speculate(1, "Dune");
        bob.awaitFrame();

        hub.disconnect("P", "ana"); // the ACL revocation hook calls this

        assertEquals(1008, ana.awaitClosed(), "the revoked socket is severed with a policy-violation close");
        assertEquals("abandoned:ana", bob.awaitFrame());
        bob.close();
    }

    @Test
    void a_denied_read_handshake_returns_403() {
        assertEquals(403, handshakeStatus("P", "no-read-session"),
                "a valid session without READ is a 403 the client must not retry");
    }

    @Test
    void an_unauthenticated_handshake_returns_401() {
        assertEquals(401, handshakeStatus("P", "expired"),
                "no/expired session is a 401 the client re-authenticates and retries");
    }

    /**
     * The container's own frame limit sits above the application's, so the application one always fires first.
     *
     * <p>Pinned because equal limits would be a silent regression of the test above: the container would reject every
     * oversize frame before any application code ran, no {@code abandoned} would be sent, and the peers would be left
     * exactly as stale as the cap exists to prevent.
     */
    @Test
    void the_container_limit_leaves_room_for_the_application_limit_to_fire_first() {
        assertTrue(SpeculationWebSocketServlet.CONTAINER_MAX_FRAME_CHARS > SpeculationEndpoint.MAX_FRAME_CHARS,
                "a container rejection cannot tell the peers anything, so it must be the backstop and not the gate");
    }

    /** A speculate frame whose JSON exceeds the endpoint's cap, padded in the (uninterpreted) payload. */
    private static String oversizeFrame(long seq) {
        StringBuilder padding = new StringBuilder();
        while (padding.length() < SpeculationEndpoint.MAX_FRAME_CHARS + 1024) {
            padding.append('x');
        }
        return Json.write(Json.obj("t", "speculate", "seq", seq,
                "ops", List.of(Json.obj("type", "attribute", "feature", "title", "new", padding.toString()))));
    }

    private int handshakeStatus(String projectId, String sessionToken) {
        CompletionException thrown = assertThrows(CompletionException.class, () -> connect(projectId, sessionToken));
        Throwable cause = thrown.getCause();
        assertTrue(cause instanceof java.net.http.WebSocketHandshakeException,
                "expected a handshake rejection but got " + cause);
        return ((java.net.http.WebSocketHandshakeException) cause).getResponse().statusCode();
    }

    /**
     * Connects and waits until the hub counts the connection. The client's handshake can complete before Jetty runs
     * the endpoint's {@code onOpen}, which is what joins the hub, so without the wait a peer's edit sent at once can be
     * broadcast before this client is a member and never reach it: seen on CI as "no frame arrived within 5s".
     * A rejected handshake throws from the constructor, before the wait.
     */
    private Client connect(String projectId, String sessionToken) throws InterruptedException {
        int before = hub.connections(projectId);
        Client client = new Client(projectId, sessionToken);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (hub.connections(projectId) <= before) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("the hub never counted the connection to " + projectId);
            }
            Thread.sleep(5);
        }
        return client;
    }

    /** A JDK-WebSocket speculation client: sends frames and summarises the ones it receives. */
    private final class Client {
        private final WebSocket socket;
        private final LinkedBlockingQueue<String> frames = new LinkedBlockingQueue<>();
        private final CountDownLatch closed = new CountDownLatch(1);
        private volatile int closeStatus = -1;

        Client(String projectId, String sessionToken) {
            HttpClient http = HttpClient.newHttpClient();
            WebSocket.Listener listener = new WebSocket.Listener() {
                private final StringBuilder buffer = new StringBuilder();

                @Override
                public void onOpen(WebSocket webSocket) {
                    webSocket.request(Long.MAX_VALUE);
                }

                @Override
                public java.util.concurrent.CompletionStage<?> onText(WebSocket webSocket, CharSequence data,
                        boolean last) {
                    buffer.append(data);
                    if (last) {
                        frames.add(summarise(buffer.toString()));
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
                    .join(); // throws CompletionException on a rejected handshake
        }

        void speculate(long seq, String title) {
            speculateRaw(Json.write(Json.obj("t", "speculate", "seq", seq,
                    "ops", List.of(Json.obj("type", "attribute", "feature", "title", "new", title)))));
        }

        void speculateRaw(String json) {
            socket.sendText(json, true).join();
        }

        void abandon() {
            socket.sendText(Json.write(Json.obj("t", "abandon")), true).join();
        }

        String awaitFrame() throws InterruptedException {
            String frame = frames.poll(5, TimeUnit.SECONDS);
            if (frame == null) {
                throw new AssertionError("no frame arrived within 5s");
            }
            return frame;
        }

        /** Whatever arrived in a short window, or null — for asserting that nothing should have. */
        String pollFrame() throws InterruptedException {
            return frames.poll(500, TimeUnit.MILLISECONDS);
        }

        int awaitClosed() throws InterruptedException {
            return closed.await(5, TimeUnit.SECONDS) ? closeStatus : -1;
        }

        void close() {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
        }
    }

    /** {@code origin#seq} for a speculated frame, {@code abandoned:origin} for an abandoned one. */
    private static String summarise(String json) {
        Map<String, Object> m = Json.parseObject(json);
        if ("speculated".equals(m.get("t"))) {
            return m.get("origin") + "#" + m.get("seq");
        }
        if ("abandoned".equals(m.get("t"))) {
            return "abandoned:" + m.get("origin");
        }
        return "?" + m.get("t");
    }
}
