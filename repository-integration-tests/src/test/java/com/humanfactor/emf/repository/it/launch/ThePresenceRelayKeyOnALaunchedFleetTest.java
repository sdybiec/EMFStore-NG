package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>{@code vellum.presence.relay=jdbc} is what joins a fleet's presence, and nothing asserted that a launched
 * node acts on it.</b>
 *
 * <h2>The gap</h2>
 *
 * {@code PresenceFleetOverJettyTest} drives this end to end and its own javadoc says how: <em>"two Jetty
 * nodes, each with its own PresenceHub, joined by one InMemoryPresenceRelay standing in for the fleet
 * relay"</em>. It constructs both hubs and the relay itself, so it proves the fan-out works <b>when
 * relayed</b> and says nothing about whether the key relays it. {@code JdbcPresenceRelayTest} covers the relay
 * against a database, also constructed directly. Delete the launcher's
 * {@code if ("jdbc".equalsIgnoreCase(config.tuning().presenceRelay()) && ds != null)} branch and both stay
 * green while a fleet that configured the relay has node-local presence: each node shows only the users
 * holding a socket to that node, with no error and no missing feature — a collaboration display that is
 * quietly wrong rather than absent, which is why this was the last of the unexamined keys worth doing.
 *
 * <h2>What is asserted, and the two controls inside one test</h2>
 *
 * Two launched nodes over one H2 database — which is what makes them a fleet, per {@code Config.isFleet()} —
 * driving the real kit transport against the real WebSocket endpoints, with real sessions and the real
 * {@code PresenceAuthorizer} rather than the stub the sibling test installs.
 *
 * <p>The control is inside the second test rather than beside it, because "bob does not see ana" has two
 * explanations and only one of them is the finding: the relay is off, or presence is broken. So the unrelayed
 * case asserts <b>both</b> — carol, on ana's own node, does see her (the socket path works), and bob, on the
 * other node, does not (it does not cross). Without the first half the test passes against a node whose
 * presence endpoint rejects every handshake.
 *
 * <p>The negative window is four poll intervals. The launcher's relay tails every second
 * ({@code JdbcPresenceRelay}'s one-argument constructor), so cross-node delivery in the first test is bounded
 * by that, and a figure derived from the code under test is the only kind of sleep this assertion could rest
 * on honestly.
 */
class ThePresenceRelayKeyOnALaunchedFleetTest {

    private static final LogMessage LOG = new LogMessage("ana", Instant.EPOCH, "seed");
    private static final String PROJECT = "shared";
    private static final Duration ARRIVES_WITHIN = Duration.ofSeconds(15);
    private static final Duration FOUR_POLL_INTERVALS = Duration.ofSeconds(4);

    @Test
    void theRelayKeyMakesAUserOnOneNodeVisibleOnAnother() throws Exception {
        String url = store("presence-relayed");
        try (ServerLauncher.Node one = ServerLauncher.launch(
                     config(url, Map.of("VELLUM_PRESENCE_RELAY", "jdbc")), datasource(url));
             ServerLauncher.Node two = ServerLauncher.launch(
                     config(url, Map.of("VELLUM_PRESENCE_RELAY", "jdbc")), datasource(url))) {
            seedSharedProject(one);

            Peer ana = peer(one, "ana");
            Peer bob = peer(two, "bob");
            ana.open();
            bob.open();
            ana.announce("na");
            bob.announce("nb");

            ana.awaitSees("bob", ARRIVES_WITHIN,
                    "vellum.presence.relay=jdbc on both nodes and 15s later ana (on node one) could not see bob "
                            + "(on node two). The launcher is not building a JdbcPresenceRelay from the key, so "
                            + "each node's hub is node-local and a fleet's collaboration display shows a "
                            + "fraction of who is present -- with no error anywhere. PresenceFleetOverJettyTest "
                            + "stays green through this, because it constructs both hubs and the relay itself");
            bob.awaitSees("ana", ARRIVES_WITHIN,
                    "the fan-out reached node one and not node two, so the relay is wired on one side only -- "
                            + "asserted in both directions because one direction is one node's listener");

            ana.close();
            bob.close();
        }
    }

    /**
     * Unrelayed is the default, and presence still works — node-locally. Both halves are needed: the first is
     * what proves the second is about the relay rather than about a broken presence endpoint.
     */
    @Test
    void withoutTheRelayKeyPresenceStaysNodeLocal() throws Exception {
        String url = store("presence-local");
        try (ServerLauncher.Node one = ServerLauncher.launch(config(url, Map.of()), datasource(url));
             ServerLauncher.Node two = ServerLauncher.launch(config(url, Map.of()), datasource(url))) {
            seedSharedProject(one);

            Peer ana = peer(one, "ana");
            Peer carol = peer(one, "carol");
            Peer bob = peer(two, "bob");
            ana.open();
            carol.open();
            bob.open();
            ana.announce("na");

            carol.awaitSees("ana", ARRIVES_WITHIN,
                    "a peer on ana's own node cannot see her, so this node's presence is not working at all and "
                            + "the cross-node assertion below would hold for a reason that has nothing to do "
                            + "with the relay key");

            Thread.sleep(FOUR_POLL_INTERVALS.toMillis());
            assertFalse(bob.sees("ana"),
                    "the relay key is absent and a peer on another node saw ana anyway, after four of the "
                            + "launcher relay's one-second poll intervals. Then presence crosses nodes whatever "
                            + "the key says, and the test above says nothing about it -- it would pass on a node "
                            + "that ignored the setting entirely. Node-local is the documented default: this is "
                            + "best-effort, non-durable state, and sharing it across a fleet is an opt-in that "
                            + "costs a table");

            ana.close();
            carol.close();
            bob.close();
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /** One H2 store shared by both nodes — a shared database is what {@code Config.isFleet()} answers to. */
    private static String store(String name) {
        return "jdbc:h2:mem:" + name + "-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    /** Jetty explicitly, because presence is a WebSocket and only that provider serves one. */
    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_DB_URL", jdbcUrl,
                "VELLUM_HTTP_PROVIDER", "jetty",
                "VELLUM_PRESENCE_ENABLED", "true",
                "VELLUM_USERS", "ana:pw,bob:pw,carol:pw",
                "VELLUM_OPERATORS", "ana"));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    /**
     * Ana shares the project and grants the other two READ, because the launched node uses the real authorizer:
     * presence is gated at the handshake by the same session and ACL the version-event stream uses, so a peer
     * without READ is denied the socket rather than shown an empty room.
     */
    private static void seedSharedProject(ServerLauncher.Node node) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        client.login("ana", "pw");
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("e1"), "Node"));
        client.share(PROJECT, project, LOG);
        client.grantRole(PROJECT, "bob", Role.READER);
        client.grantRole(PROJECT, "carol", Role.READER);
    }

    private static Peer peer(ServerLauncher.Node node, String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        client.login(user, "pw");
        return new Peer(new WebSocketPresenceTransport(client));
    }

    /** One presence client against a launched node: the kit transport, its channel, and a registry of snapshots. */
    private static final class Peer {
        private final WebSocketPresenceTransport transport;
        private final PresenceRegistry registry = new PresenceRegistry();
        private PresenceChannel channel;

        Peer(WebSocketPresenceTransport transport) {
            this.transport = transport;
        }

        void open() {
            channel = transport.open(PROJECT, peers -> registry.replace(PROJECT, peers));
        }

        void announce(String element) {
            channel.announce(ModelElementId.fromString(element));
        }

        /** Membership rather than an exact list: snapshot ordering is {@code PresenceHubSnapshotOrderingTest}'s subject. */
        boolean sees(String username) {
            return registry.presentIn(PROJECT).stream().map(Presence::username).anyMatch(username::equals);
        }

        void awaitSees(String username, Duration within, String message) throws InterruptedException {
            long deadline = System.nanoTime() + within.toNanos();
            do {
                if (sees(username)) {
                    return;
                }
                Thread.sleep(50);
            } while (System.nanoTime() < deadline);
            assertTrue(false, message + ". Saw: "
                    + registry.presentIn(PROJECT).stream().map(Presence::username).toList());
        }

        void close() {
            if (channel != null) {
                channel.close();
            }
        }
    }
}
