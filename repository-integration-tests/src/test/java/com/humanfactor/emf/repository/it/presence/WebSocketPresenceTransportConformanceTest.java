package com.humanfactor.emf.repository.it.presence;

import com.humanfactor.emf.repository.clientkit.realtime.PresenceTransport;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.clientkit.testkit.PresenceTransportContract;
import com.humanfactor.emf.repository.presence.PresenceAuthorizer;
import com.humanfactor.emf.repository.presence.PresenceHub;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;

import java.net.URI;
import java.net.http.HttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * The production {@link WebSocketPresenceTransport} against the same {@link PresenceTransportContract} as the
 * in-memory hub, over a real Jetty {@code PresenceEndpoint} and {@code PresenceHub}.
 *
 * <p>This is the pairing that gives the contract its worth: the client's {@code PresenceCodec} and the server's
 * {@code PresenceWire} are two independent implementations of one wire, the connection is a real socket, and every
 * observation here crosses it. The in-memory hub delivers synchronously in-process; if a rule the contract states
 * were an artefact of that, it would not survive here.
 */
class WebSocketPresenceTransportConformanceTest extends PresenceTransportContract {

    private JettyHttpServer server;
    private String baseUrl;

    /** Same stub authorizer the neighbouring Jetty tests use: {@code <user>-token} grants READ as that user. */
    private static PresenceAuthorizer.Decision authorize(String sessionId, String projectId) {
        return sessionId != null && sessionId.endsWith("-token")
                ? PresenceAuthorizer.Decision.authorized(sessionId.substring(0, sessionId.length() - "-token".length()))
                : PresenceAuthorizer.Decision.denied();
    }

    @BeforeEach
    void startServer() {
        server = new JettyHttpServer(exchange -> { /* the JSON path is unused here */ }, 0)
                .withPresence(new PresenceHub(), WebSocketPresenceTransportConformanceTest::authorize)
                .start();
        baseUrl = "http://localhost:" + server.port();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    @Override
    protected PresenceTransport transportFor(String username) {
        RepositoryHttpClient client = new RepositoryHttpClient(URI.create(baseUrl), HttpClient.newHttpClient())
                .useSession(username + "-token");
        return new WebSocketPresenceTransport(client, WebSocketPresenceTransport.DEFAULT_HEARTBEAT);
    }
}
