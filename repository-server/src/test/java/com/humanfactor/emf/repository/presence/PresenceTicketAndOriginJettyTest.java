package com.humanfactor.emf.repository.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Integration coverage of the presence WebSocket's browser auth (ADR 0015 phase 0.4) on a real Jetty host: a
 * {@code ?ticket=} query parameter authenticates the upgrade when the browser cannot send the {@code X-Session-Id}
 * header, and cross-site upgrades are refused by an {@code Origin} allowlist (anti-CSWSH). Driven by JDK
 * {@link WebSocket} clients, which can set both an {@code Origin} header and a query string to stand in for a browser.
 */
class PresenceTicketAndOriginJettyTest {

    private static final String ALLOWED_ORIGIN = "https://app.example";
    private static final Set<String> ALLOWLIST = Set.of(ALLOWED_ORIGIN);

    private JettyHttpServer server;
    private String baseWsUrl;

    /** "&lt;user&gt;-token" ⇒ AUTHORIZED as &lt;user&gt;; null/"expired" ⇒ 401; anything else ⇒ 403. */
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

    /** The single valid ticket "good" resolves to the session "ana-token"; everything else is unredeemable. */
    private static final StreamTicketResolver TICKETS =
            (ticket, projectId) -> "good".equals(ticket) ? Optional.of("ana-token") : Optional.empty();

    @BeforeEach
    void startServer() {
        server = new JettyHttpServer(exchange -> { /* JSON path unused */ }, 0)
                .withPresence(new PresenceHub(), PresenceTicketAndOriginJettyTest::authorize, ALLOWLIST, TICKETS)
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
    void aValidTicketAuthorizesWhenNoHeaderIsSent() {
        WebSocket socket = connect("P", null, "good", ALLOWED_ORIGIN); // browser: no header, ticket in the URL, Origin
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
    }

    @Test
    void anAllowlistedOriginWithHeaderAuthAuthorizes() {
        WebSocket socket = connect("P", "ana-token", null, ALLOWED_ORIGIN);
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
    }

    @Test
    void aSameOriginBrowserUpgradeIsAllowedWithoutBeingAllowlisted() {
        // The desktop / server-serves-UI case (ADR 0015 phase 5): the SPA is served by this very server, so its Origin
        // targets the server's own host:port — not in the cross-origin allowlist, but inherently CSWSH-safe, so allowed.
        String sameOrigin = "http://localhost:" + server.port();
        WebSocket socket = connect("P", "ana-token", null, sameOrigin);
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
    }

    @Test
    void aHeaderlessNonBrowserClientIsUnaffectedByTheAllowlist() {
        WebSocket socket = connect("P", "ana-token", null, null); // no Origin ⇒ not a browser ⇒ allowlist not applied
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
    }

    @Test
    void aDisallowedOriginIsRejectedWith403() {
        assertEquals(403, handshakeStatus("P", "ana-token", null, "https://evil.example"),
                "a cross-site (non-allow-listed) browser upgrade is refused — CSWSH protection");
    }

    @Test
    void anInvalidTicketWithNoHeaderIs401() {
        assertEquals(401, handshakeStatus("P", null, "bad-ticket", ALLOWED_ORIGIN),
                "an unredeemable ticket resolves to no session ⇒ 401");
    }

    @Test
    void noCredentialsIs401() {
        assertEquals(401, handshakeStatus("P", null, null, ALLOWED_ORIGIN),
                "no header and no ticket ⇒ 401");
    }

    /** Builds a presence WebSocket, optionally setting the session header, a {@code ?ticket=}, and an {@code Origin}. */
    private WebSocket connect(String projectId, String sessionToken, String ticket, String origin) {
        WebSocket.Builder builder = HttpClient.newHttpClient().newWebSocketBuilder();
        if (sessionToken != null) {
            builder.header("X-Session-Id", sessionToken);
        }
        if (origin != null) {
            builder.header("Origin", origin);
        }
        String uri = baseWsUrl + projectId + (ticket == null ? "" : "?ticket=" + ticket);
        return builder.buildAsync(URI.create(uri), new WebSocket.Listener() { }).join();
    }

    /** Attempts a handshake expected to be rejected, returning the HTTP status the server used. */
    private int handshakeStatus(String projectId, String sessionToken, String ticket, String origin) {
        CompletionException thrown = assertThrows(CompletionException.class,
                () -> connect(projectId, sessionToken, ticket, origin));
        Throwable cause = thrown.getCause();
        assertTrue(cause instanceof WebSocketHandshakeException, "expected a handshake rejection but got " + cause);
        return ((WebSocketHandshakeException) cause).getResponse().statusCode();
    }
}
