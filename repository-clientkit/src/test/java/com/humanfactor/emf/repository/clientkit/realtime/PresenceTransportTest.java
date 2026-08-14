package com.humanfactor.emf.repository.clientkit.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

/**
 * The {@link PresenceTransport} seam feeding a {@link PresenceRegistry}, exercised end-to-end over an in-memory
 * server that relays every message through the real {@link PresenceCodec} — so this proves the seam, the registry
 * snapshot path, and the wire codec together, as a faithful loopback of the eventual WebSocket.
 */
class PresenceTransportTest {

    private final AtomicLong clock = new AtomicLong(0);
    private final LongSupplier now = clock::get;

    private static ModelElementId node(String id) {
        return ModelElementId.fromString(id);
    }

    /** Bind a transport channel to a registry the way the RCP will: every snapshot replaces the project view. */
    private PresenceChannel bind(PresenceTransport transport, String projectId, PresenceRegistry registry) {
        return transport.open(projectId, peers -> registry.replace(projectId, peers));
    }

    @Test
    void twoClientsSeeEachOtherViaSnapshots() {
        InMemoryPresenceServer server = new InMemoryPresenceServer();
        PresenceRegistry anaView = new PresenceRegistry(Duration.ofSeconds(30), now);
        PresenceRegistry bobView = new PresenceRegistry(Duration.ofSeconds(30), now);

        PresenceChannel ana = bind(new InMemoryPresenceTransport(server, "ana", now), "P", anaView);
        PresenceChannel bob = bind(new InMemoryPresenceTransport(server, "bob", now), "P", bobView);

        ana.announce(node("na"));
        bob.announce(node("nb"));

        // Each client's registry reflects the full peer set, via the server's snapshots through the codec.
        assertEquals(List.of("ana", "bob"), anaView.presentIn("P").stream().map(Presence::username).toList());
        assertEquals(List.of("ana", "bob"), bobView.presentIn("P").stream().map(Presence::username).toList());
        // The structure node made the round trip.
        assertEquals("na", peerOf(anaView, "P", "ana").structureNode().value());
        assertEquals("nb", peerOf(anaView, "P", "bob").structureNode().value());

        ana.close();
        bob.close();
    }

    @Test
    void announcingANewNodeRestampsButAHeartbeatKeepsSince() {
        InMemoryPresenceServer server = new InMemoryPresenceServer();
        PresenceRegistry view = new PresenceRegistry(Duration.ofSeconds(30), now);
        PresenceChannel ana = bind(new InMemoryPresenceTransport(server, "ana", now), "P", view);

        clock.set(1_000);
        ana.announce(node("na"));
        Instant firstSince = peerOf(view, "P", "ana").since();

        clock.set(5_000);
        ana.announce(node("na")); // same node → heartbeat, since unchanged
        assertEquals(firstSince, peerOf(view, "P", "ana").since());

        clock.set(9_000);
        ana.announce(node("nb")); // moved → since restamps
        assertEquals(Instant.ofEpochMilli(9_000), peerOf(view, "P", "ana").since());
        ana.close();
    }

    @Test
    void withdrawRemovesTheLocalPeerButKeepsTheChannel() {
        InMemoryPresenceServer server = new InMemoryPresenceServer();
        PresenceRegistry anaView = new PresenceRegistry(Duration.ofSeconds(30), now);
        PresenceRegistry bobView = new PresenceRegistry(Duration.ofSeconds(30), now);
        PresenceChannel ana = bind(new InMemoryPresenceTransport(server, "ana", now), "P", anaView);
        PresenceChannel bob = bind(new InMemoryPresenceTransport(server, "bob", now), "P", bobView);

        ana.announce(node("na"));
        bob.announce(node("nb"));
        ana.withdraw();

        assertEquals(List.of("bob"), bobView.presentIn("P").stream().map(Presence::username).toList());
        // ana can announce again on the same still-open channel
        ana.announce(node("na2"));
        assertEquals(List.of("ana", "bob"), bobView.presentIn("P").stream().map(Presence::username).toList());
        ana.close();
        bob.close();
    }

    @Test
    void closingAChannelDropsThePeerForEveryoneElse() {
        InMemoryPresenceServer server = new InMemoryPresenceServer();
        PresenceRegistry bobView = new PresenceRegistry(Duration.ofSeconds(30), now);
        PresenceChannel ana = bind(new InMemoryPresenceTransport(server, "ana", now), "P",
                new PresenceRegistry(Duration.ofSeconds(30), now));
        PresenceChannel bob = bind(new InMemoryPresenceTransport(server, "bob", now), "P", bobView);

        ana.announce(node("na"));
        bob.announce(node("nb"));
        assertEquals(2, bobView.presentIn("P").size());

        ana.close();
        assertEquals(List.of("bob"), bobView.presentIn("P").stream().map(Presence::username).toList());
        bob.close();
    }

    @Test
    void presenceIsScopedPerProject() {
        InMemoryPresenceServer server = new InMemoryPresenceServer();
        PresenceRegistry view = new PresenceRegistry(Duration.ofSeconds(30), now);
        InMemoryPresenceTransport transport = new InMemoryPresenceTransport(server, "ana", now);
        PresenceChannel inP = bind(transport, "P", view);
        PresenceChannel inQ = bind(transport, "Q", view);

        inP.announce(node("na"));

        assertEquals(1, view.presentIn("P").size());
        assertTrue(view.presentIn("Q").isEmpty(), "an announce in P must not appear in Q");
        inP.close();
        inQ.close();
    }

    private static Presence peerOf(PresenceRegistry registry, String projectId, String user) {
        return registry.presentIn(projectId).stream()
                .filter(p -> p.username().equals(user))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no presence for " + user));
    }

    // ---- in-memory loopback double for the WebSocket server (Phase 2 builds the real one) -----------------------

    /**
     * A same-JVM stand-in for the presence server: per-project connections, and a full {@code present} snapshot
     * broadcast on every change. Every message crosses the {@link PresenceCodec}, so the test drives the real wire.
     */
    private static final class InMemoryPresenceServer {
        private final Map<String, List<Conn>> byProject = new LinkedHashMap<>();

        synchronized Conn join(String projectId, String username, Consumer<String> inbound) {
            Conn conn = new Conn(username, inbound);
            byProject.computeIfAbsent(projectId, k -> new ArrayList<>()).add(conn);
            conn.inbound.accept(PresenceCodec.encode(snapshot(projectId))); // hand the newcomer the current view
            return conn;
        }

        synchronized void onFrame(String projectId, Conn conn, String frameJson) {
            PresenceFrame frame = PresenceCodec.decode(frameJson);
            if (frame instanceof PresenceFrame.Announce announce) {
                conn.current = new Presence(conn.username, announce.structureNode(), announce.since());
                broadcast(projectId);
            } else if (frame instanceof PresenceFrame.Withdraw) {
                conn.current = null;
                broadcast(projectId);
            } else if (frame instanceof PresenceFrame.Ping) {
                conn.inbound.accept(PresenceCodec.encode(new PresenceFrame.Pong()));
            }
        }

        synchronized void leave(String projectId, Conn conn) {
            List<Conn> conns = byProject.get(projectId);
            if (conns != null && conns.remove(conn)) {
                broadcast(projectId);
            }
        }

        private void broadcast(String projectId) {
            String frame = PresenceCodec.encode(snapshot(projectId));
            for (Conn conn : byProject.getOrDefault(projectId, List.of())) {
                conn.inbound.accept(frame);
            }
        }

        private PresenceFrame.Present snapshot(String projectId) {
            List<Presence> peers = new ArrayList<>();
            for (Conn conn : byProject.getOrDefault(projectId, List.of())) {
                if (conn.current != null) {
                    peers.add(conn.current);
                }
            }
            return new PresenceFrame.Present(peers);
        }
    }

    private static final class Conn {
        final String username;
        final Consumer<String> inbound; // the client's inbound frame sink (raw JSON, as over the socket)
        Presence current;

        Conn(String username, Consumer<String> inbound) {
            this.username = username;
            this.inbound = inbound;
        }
    }

    /** A {@link PresenceTransport} for one authenticated user over an {@link InMemoryPresenceServer}. */
    private static final class InMemoryPresenceTransport implements PresenceTransport {
        private final InMemoryPresenceServer server;
        private final String username;
        private final LongSupplier clock;

        InMemoryPresenceTransport(InMemoryPresenceServer server, String username, LongSupplier clock) {
            this.server = server;
            this.username = username;
            this.clock = clock;
        }

        @Override
        public PresenceChannel open(String projectId, Consumer<List<Presence>> onPresence) {
            Consumer<String> inbound = frameJson -> {
                PresenceFrame frame = PresenceCodec.decode(frameJson);
                if (frame instanceof PresenceFrame.Present present) {
                    onPresence.accept(present.peers());
                }
            };
            Conn conn = server.join(projectId, username, inbound);
            return new Channel(projectId, conn);
        }

        /** The channel manages the stable {@code since} per node and relays announce/withdraw as encoded frames. */
        private final class Channel implements PresenceChannel {
            private final String projectId;
            private final Conn conn;
            private ModelElementId lastNode;
            private Instant since;

            Channel(String projectId, Conn conn) {
                this.projectId = projectId;
                this.conn = conn;
            }

            @Override
            public void announce(ModelElementId structureNode) {
                if (!structureNode.equals(lastNode)) {
                    since = Instant.ofEpochMilli(clock.getAsLong()); // a move restamps; a re-announce keeps it
                    lastNode = structureNode;
                }
                server.onFrame(projectId, conn,
                        PresenceCodec.encode(new PresenceFrame.Announce(structureNode, since)));
            }

            @Override
            public void withdraw() {
                lastNode = null;
                since = null;
                server.onFrame(projectId, conn, PresenceCodec.encode(new PresenceFrame.Withdraw()));
            }

            @Override
            public void close() {
                server.leave(projectId, conn);
            }
        }
    }
}
