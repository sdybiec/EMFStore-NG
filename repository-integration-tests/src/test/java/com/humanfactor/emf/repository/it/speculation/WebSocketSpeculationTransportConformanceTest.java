package com.humanfactor.emf.repository.it.speculation;

import com.humanfactor.emf.repository.clientkit.realtime.SpeculationTransport;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketSpeculationTransport;
import com.humanfactor.emf.repository.clientkit.testkit.SpeculationTransportContract;
import com.humanfactor.emf.repository.presence.PresenceAuthorizer;
import com.humanfactor.emf.repository.speculation.SpeculationHub;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;

import java.net.URI;
import java.net.http.HttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The production {@link WebSocketSpeculationTransport} against the same {@link SpeculationTransportContract} as the
 * in-memory hub, over a real Jetty {@code SpeculationEndpoint} and {@link SpeculationHub}.
 *
 * <p>This is the pairing that gives the contract its worth. The kit's {@code SpeculationCodec} and the server's
 * {@code SpeculationWire} are two independent implementations of one wire, the connection is a real socket, and
 * every observation here crosses it — so a rule the contract states that was only an artefact of the fake's
 * synchronous in-process delivery would not survive.
 *
 * <p>It is also where the fake's two <em>borrowed</em> rules are checked against the thing they were borrowed from:
 * the in-memory hub reproduces the server's self-exclusion and abandon-on-close, and those cases pass here only if
 * the real hub agrees.
 */
class WebSocketSpeculationTransportConformanceTest extends SpeculationTransportContract {

    private JettyHttpServer server;
    private SpeculationHub hub;
    private String baseUrl;

    /** Same stub authorizer the neighbouring Jetty tests use: {@code <user>-token} grants READ as that user. */
    private static PresenceAuthorizer.Decision authorize(String sessionId, String projectId) {
        return sessionId != null && sessionId.endsWith("-token")
                ? PresenceAuthorizer.Decision.authorized(sessionId.substring(0, sessionId.length() - "-token".length()))
                : PresenceAuthorizer.Decision.denied();
    }

    @BeforeEach
    void startServer() {
        hub = new SpeculationHub();
        server = new JettyHttpServer(exchange -> { /* the JSON path is unused here */ }, 0)
                .withSpeculation(hub, WebSocketSpeculationTransportConformanceTest::authorize)
                .start();
        baseUrl = "http://localhost:" + server.port();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    /**
     * <b>The join this transport does not wait for.</b> {@code openSpeculationChannel} connects synchronously, so
     * a {@code Watcher}'s constructor returns once the WebSocket handshake completes — but the server subscribes
     * in {@code SpeculationEndpoint.onOpen}, which Jetty runs <em>after</em> the handshake, on its own thread. A
     * peer that speculates in the next statement can therefore be broadcast to a subscriber set the receiver has
     * not entered, and the receiver sees nothing at all.
     *
     * <p>That is what failed once in a module run: {@code expected: <[ana#1:D]> but was: <[]>}, in the one
     * contract test that opens its receiver <em>last</em>. Nine of the ten open the receiver first and so pay for
     * the sender's whole handshake before speculating, which is why the race had not been seen before — a wider
     * window, not an absent one.
     *
     * <p>{@link SpeculationHub#connections} is the server's own answer to "who is joined", documented for exactly
     * this. Polling it is a <b>positive handshake</b> rather than a longer wait: nothing here sleeps a fixed
     * interval and hopes.
     */
    @Override
    protected void awaitJoined(int live) {
        long deadline = System.nanoTime() + timeout().toNanos();
        while (hub.connections(projectId()) < live) {
            if (System.nanoTime() > deadline) {
                fail("only " + hub.connections(projectId()) + " of " + live + " channels joined the hub within "
                        + timeout() + ". The handshake completed, so this is the server-side join not happening "
                        + "rather than a connection that failed");
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }
    }

    @Override
    protected SpeculationTransport transportFor(String username) {
        RepositoryHttpClient client = new RepositoryHttpClient(URI.create(baseUrl), HttpClient.newHttpClient())
                .useSession(username + "-token");
        return new WebSocketSpeculationTransport(client);
    }
}
