package com.humanfactor.emf.repository.it.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.presence.PresenceAuthorizer;
import com.humanfactor.emf.repository.presence.PresenceHub;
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
 * End-to-end presence over a real Jetty WebSocket (design note {@code presence-websocket-channel.md}), driving the
 * <em>actual</em> kit {@link WebSocketPresenceTransport} against the <em>actual</em> server
 * {@code PresenceEndpoint}/{@code PresenceHub}. This is the strongest pin of the contract: the kit's
 * {@code PresenceCodec} and the server's {@code PresenceWire} — two independent implementations of one wire — must
 * agree, and the client's WebSocket mechanics must carry it. Mirrors {@code RealtimeSyncOverJettyTest}.
 */
class PresenceOverJettyTest {

    private JettyHttpServer server;
    private String baseUrl;

    /** Stub authorizer (auth itself is covered by the Phase 2 Jetty test): "&lt;user&gt;-token" grants READ as user. */
    private static PresenceAuthorizer.Decision authorize(String sessionId, String projectId) {
        return sessionId != null && sessionId.endsWith("-token")
                ? PresenceAuthorizer.Decision.authorized(sessionId.substring(0, sessionId.length() - "-token".length()))
                : PresenceAuthorizer.Decision.denied();
    }

    @BeforeEach
    void startServer() {
        server = new JettyHttpServer(exchange -> { /* JSON path unused */ }, 0)
                .withPresence(new PresenceHub(), PresenceOverJettyTest::authorize)
                .start();
        baseUrl = "http://localhost:" + server.port();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop();
        }
    }

    private Peer peer(String user) {
        return peer(user, WebSocketPresenceTransport.DEFAULT_HEARTBEAT);
    }

    private Peer peer(String user, Duration heartbeat) {
        RepositoryHttpClient client = new RepositoryHttpClient(URI.create(baseUrl), HttpClient.newHttpClient())
                .useSession(user + "-token");
        return new Peer(new WebSocketPresenceTransport(client, heartbeat));
    }

    @Test
    void twoClientsSeeEachOtherThroughTheRealTransportAndEndpoint() throws Exception {
        Peer ana = peer("ana");
        Peer bob = peer("bob");
        ana.open("P");
        bob.open("P");

        ana.announce("na");
        bob.announce("nb");

        ana.awaitUsers("P", "ana", "bob");
        bob.awaitUsers("P", "ana", "bob");
        // The structure node survived the round trip through both wire implementations.
        assertEquals("na", ana.peerNode("P", "ana"));
        assertEquals("nb", ana.peerNode("P", "bob"));

        ana.close();
        bob.close();
    }

    @Test
    void withdrawAndCloseRemoveThePeer() throws Exception {
        Peer ana = peer("ana");
        Peer bob = peer("bob");
        ana.open("P");
        bob.open("P");
        ana.announce("na");
        bob.announce("nb");
        bob.awaitUsers("P", "ana", "bob");

        ana.withdraw();
        bob.awaitUsers("P", "bob");

        ana.announce("na2"); // the channel is still open — can re-announce
        bob.awaitUsers("P", "ana", "bob");

        ana.close();
        bob.awaitUsers("P", "bob");
        bob.close();
    }

    @Test
    void presenceIsScopedPerProject() throws Exception {
        Peer anaInP = peer("ana");
        Peer bobInQ = peer("bob");
        anaInP.open("P");
        bobInQ.open("Q");
        anaInP.announce("na");
        bobInQ.announce("nb");

        bobInQ.awaitUsers("Q", "bob"); // Q sees only Q's peers
        assertEquals(List.of(), anaInP.users("Q"));

        anaInP.close();
        bobInQ.close();
    }

    @Test
    void anIdleSocketReconnectsTransparentlyAndReannounces() throws Exception {
        restartWithIdle(Duration.ofMillis(600)); // short idle so a silent socket drops quickly

        Peer ana = peer("ana");
        ana.open("P");
        ana.announce("na"); // then goes idle — its socket times out with no other traffic to keep it alive

        // On the fresh socket after a reconnect, the rejoin snapshot is empty (ana has not re-announced yet); that
        // empty snapshot — arriving after ana was present — is the unambiguous proof the socket dropped and the
        // client transparently reconnected, and the [ana] that follows is the automatic re-announce.
        int afterPresent = ana.awaitSnapshot(List.of("ana"), 0);
        int afterRejoin = ana.awaitSnapshot(List.of(), afterPresent);
        ana.awaitSnapshot(List.of("ana"), afterRejoin);
        ana.close();
    }

    @Test
    void aHeartbeatKeepsAnIdleSocketAliveSoItNeverDropsAndReconnects() throws Exception {
        restartWithIdle(Duration.ofSeconds(2)); // same short idle, but now the heartbeat outruns it

        // A heartbeat well under the 2s idle window: the periodic ping keeps resetting the server's idle timer, so a
        // connected-but-silent user never trips it.
        Peer ana = peer("ana", Duration.ofMillis(300));
        ana.open("P");
        ana.announce("na"); // then goes quiet — only the heartbeat travels the socket

        int afterPresent = ana.awaitSnapshot(List.of("ana"), 0);
        // Stay idle for longer than the idle window; had the socket dropped, the reconnect would push an empty rejoin
        // snapshot (as anIdleSocketReconnectsTransparentlyAndReannounces asserts it does with the default heartbeat).
        Thread.sleep(Duration.ofSeconds(3).toMillis());
        ana.assertNoSnapshotSince(List.of(), afterPresent); // no [] ⇒ the socket was never dropped
        ana.close();
    }

    private void restartWithIdle(Duration idle) {
        server.stop();
        server = new JettyHttpServer(exchange -> { }, 0)
                .withPresence(new PresenceHub(), PresenceOverJettyTest::authorize, idle)
                .start();
        baseUrl = "http://localhost:" + server.port();
    }

    /** One presence client: a transport, a channel, and a registry fed by its snapshots. */
    private static final class Peer {
        private final WebSocketPresenceTransport transport;
        private final PresenceRegistry registry = new PresenceRegistry();
        // Every snapshot this client received, in order (usernames, sorted) — used to observe a drop then recovery.
        private final List<List<String>> history = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        private PresenceChannel channel;

        Peer(WebSocketPresenceTransport transport) {
            this.transport = transport;
        }

        void open(String projectId) {
            channel = transport.open(projectId, peers -> {
                history.add(peers.stream().map(Presence::username).sorted().toList());
                registry.replace(projectId, peers);
            });
        }

        void announce(String node) {
            channel.announce(ModelElementId.fromString(node));
        }

        /** Wait until {@code want} appears as a snapshot at or after index {@code fromIndex}; returns its index+1. */
        int awaitSnapshot(List<String> want, int fromIndex) throws InterruptedException {
            int[] found = {-1};
            await(() -> {
                synchronized (history) {
                    for (int i = fromIndex; i < history.size(); i++) {
                        if (history.get(i).equals(want)) {
                            found[0] = i;
                            return true;
                        }
                    }
                }
                return false;
            }, () -> "snapshot " + want + " never arrived; history=" + history);
            return found[0] + 1;
        }

        /** Fail if any snapshot at or after {@code fromIndex} equals {@code unwanted} (e.g. an empty rejoin snapshot). */
        void assertNoSnapshotSince(List<String> unwanted, int fromIndex) {
            synchronized (history) {
                for (int i = fromIndex; i < history.size(); i++) {
                    if (history.get(i).equals(unwanted)) {
                        throw new AssertionError("unexpected snapshot " + unwanted + " at " + i + "; history=" + history);
                    }
                }
            }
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

        String peerNode(String projectId, String user) {
            return registry.presentIn(projectId).stream()
                    .filter(p -> p.username().equals(user))
                    .map(p -> p.structureNode().value())
                    .findFirst()
                    .orElseThrow();
        }

        /** Poll until the registry's view of a project is exactly {@code expected} (snapshots arrive async). */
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
