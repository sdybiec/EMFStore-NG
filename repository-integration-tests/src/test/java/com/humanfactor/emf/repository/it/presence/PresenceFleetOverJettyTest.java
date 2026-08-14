package com.humanfactor.emf.repository.it.presence;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.presence.InMemoryPresenceRelay;
import com.humanfactor.emf.repository.presence.PresenceAuthorizer;
import com.humanfactor.emf.repository.presence.PresenceHub;
import com.humanfactor.emf.repository.presence.PresenceRelay;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.jetty.JettyHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * End-to-end fleet presence (design note {@code presence-websocket-channel.md}, Phase 6): <em>two</em> Jetty nodes,
 * each with its own {@link PresenceHub}, joined by one {@link InMemoryPresenceRelay} standing in for the fleet relay.
 * A user connected to node 1 must be visible to a user connected to node 2 and vice versa — the whole point of the
 * cross-node fan-out — driving the <em>actual</em> kit transport against the <em>actual</em> endpoints. This is the
 * multi-node analog of {@link PresenceOverJettyTest}; the difference is only that the two hubs share a relay.
 */
class PresenceFleetOverJettyTest {

    private JettyHttpServer node1;
    private JettyHttpServer node2;
    private String url1;
    private String url2;

    /** Stub authorizer (auth itself is covered elsewhere): "&lt;user&gt;-token" grants READ as user. */
    private static PresenceAuthorizer.Decision authorize(String sessionId, String projectId) {
        return sessionId != null && sessionId.endsWith("-token")
                ? PresenceAuthorizer.Decision.authorized(sessionId.substring(0, sessionId.length() - "-token".length()))
                : PresenceAuthorizer.Decision.denied();
    }

    @BeforeEach
    void startFleet() {
        PresenceRelay relay = new InMemoryPresenceRelay(); // both nodes' hubs relay through this one bus
        node1 = jettyNode(hub(relay, "node-1"));
        node2 = jettyNode(hub(relay, "node-2"));
        url1 = "http://localhost:" + node1.port();
        url2 = "http://localhost:" + node2.port();
    }

    private static PresenceHub hub(PresenceRelay relay, String nodeId) {
        return new PresenceHub(Duration.ofSeconds(30), System::currentTimeMillis, relay, nodeId);
    }

    private static JettyHttpServer jettyNode(PresenceHub hub) {
        return new JettyHttpServer(exchange -> { /* JSON path unused */ }, 0)
                .withPresence(hub, PresenceFleetOverJettyTest::authorize)
                .start();
    }

    @AfterEach
    void stopFleet() {
        if (node1 != null) {
            node1.stop();
        }
        if (node2 != null) {
            node2.stop();
        }
    }

    private Peer peer(String baseUrl, String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(URI.create(baseUrl), HttpClient.newHttpClient())
                .useSession(user + "-token");
        return new Peer(new WebSocketPresenceTransport(client));
    }

    @Test
    void aUserOnOneNodeIsVisibleToAUserOnAnotherThroughTheRelay() throws Exception {
        Peer ana = peer(url1, "ana"); // connected to node 1
        Peer bob = peer(url2, "bob"); // connected to node 2
        ana.open("P");
        bob.open("P");

        ana.announce("na");
        bob.announce("nb");

        // Each peer, though connected to a different node, sees both — the relay fanned the announces across nodes.
        ana.awaitUsers("P", "ana", "bob");
        bob.awaitUsers("P", "ana", "bob");

        // A withdraw on one node propagates to the other.
        bob.withdraw();
        ana.awaitUsers("P", "ana");

        ana.close();
        bob.close();
    }

    /** One presence client: a transport, a channel, and a registry fed by its snapshots. */
    private static final class Peer {
        private final WebSocketPresenceTransport transport;
        private final PresenceRegistry registry = new PresenceRegistry();
        private PresenceChannel channel;

        Peer(WebSocketPresenceTransport transport) {
            this.transport = transport;
        }

        void open(String projectId) {
            channel = transport.open(projectId, peers -> registry.replace(projectId, peers));
        }

        void announce(String node) {
            channel.announce(ModelElementId.fromString(node));
        }

        void withdraw() {
            channel.withdraw();
        }

        void close() {
            channel.close();
        }

        List<String> users(String projectId) {
            return registry.presentIn(projectId).stream().map(Presence::username).toList();
        }

        void awaitUsers(String projectId, String... expected) throws InterruptedException {
            await(() -> users(projectId).equals(List.of(expected)),
                    () -> "expected " + List.of(expected) + " but saw " + users(projectId));
        }
    }

    private static void await(Supplier<Boolean> condition, Supplier<String> onTimeout) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.get()) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError(onTimeout.get());
    }
}
