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
                .withSpeculation(new SpeculationHub(), WebSocketSpeculationTransportConformanceTest::authorize)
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
    protected SpeculationTransport transportFor(String username) {
        RepositoryHttpClient client = new RepositoryHttpClient(URI.create(baseUrl), HttpClient.newHttpClient())
                .useSession(username + "-token");
        return new WebSocketSpeculationTransport(client);
    }
}
