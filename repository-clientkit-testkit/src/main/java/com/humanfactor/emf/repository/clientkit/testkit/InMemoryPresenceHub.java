package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceCodec;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceFrame;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceTransport;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * An in-memory presence fleet: a hub plus the {@link PresenceTransport}s that join it, for use as the fake half of
 * {@link PresenceTransportContract} and as the shared double for headless presence tests.
 *
 * <p>Like the sync fake beside it this is a real implementation rather than a stub — it keeps per-project
 * connections, broadcasts a full snapshot on every change, and drops a member when its channel closes. It also
 * goes through {@link PresenceCodec}, so the fake exercises the same encode/decode the WebSocket binding does
 * instead of passing live objects around; a codec that could not round-trip a frame would fail here too.
 *
 * <p>Delivery is synchronous and in-process, which is a stronger guarantee than the seam promises. That is
 * deliberate and harmless: the contract never asserts delivery, so a fake that always delivers cannot make a case
 * pass that a lossier transport would fail — it only makes the fake's runs fast and deterministic.
 */
public final class InMemoryPresenceHub {

    private final Map<String, List<Conn>> byProject = new LinkedHashMap<>();

    /** A transport that joins this hub as {@code username}, stamping moves from the wall clock. */
    public PresenceTransport transportFor(String username) {
        return (projectId, onPresence) -> {
            Conn conn = join(projectId, username, frameJson -> {
                if (PresenceCodec.decode(frameJson) instanceof PresenceFrame.Present present) {
                    onPresence.accept(present.peers());
                }
            });
            return new HubChannel(projectId, conn);
        };
    }

    /** The peers currently announced on {@code projectId}, for a test that wants to look at the hub directly. */
    public synchronized List<Presence> peers(String projectId) {
        return snapshot(projectId).peers();
    }

    private synchronized Conn join(String projectId, String username, Consumer<String> inbound) {
        Conn conn = new Conn(username, inbound);
        byProject.computeIfAbsent(projectId, key -> new ArrayList<>()).add(conn);
        conn.inbound.accept(PresenceCodec.encode(snapshot(projectId))); // the newcomer gets the current view
        return conn;
    }

    private synchronized void onFrame(String projectId, Conn conn, String frameJson) {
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

    private synchronized void leave(String projectId, Conn conn) {
        List<Conn> conns = byProject.get(projectId);
        if (conns != null && conns.remove(conn)) {
            broadcast(projectId);
        }
    }

    private void broadcast(String projectId) {
        String frame = PresenceCodec.encode(snapshot(projectId));
        for (Conn conn : List.copyOf(byProject.getOrDefault(projectId, List.of()))) {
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

    /** One joined client. */
    private static final class Conn {
        private final String username;
        private final Consumer<String> inbound;
        private volatile Presence current;

        Conn(String username, Consumer<String> inbound) {
            this.username = username;
            this.inbound = inbound;
        }
    }

    /**
     * Holds the stable {@code since} per node — the seam's idempotence rule lives on the client side of every
     * binding, so it lives here too: a re-announce of the same node reuses the stamp, a different node restamps.
     */
    private final class HubChannel implements PresenceChannel {
        private final String projectId;
        private final Conn conn;
        private ModelElementId lastNode;
        private Instant since;
        private boolean closed;

        HubChannel(String projectId, Conn conn) {
            this.projectId = projectId;
            this.conn = conn;
        }

        @Override
        public void announce(ModelElementId structureNode) {
            if (!structureNode.equals(lastNode)) {
                since = Instant.now();
                lastNode = structureNode;
            }
            onFrame(projectId, conn, PresenceCodec.encode(new PresenceFrame.Announce(structureNode, since)));
        }

        @Override
        public void withdraw() {
            lastNode = null;
            since = null;
            onFrame(projectId, conn, PresenceCodec.encode(new PresenceFrame.Withdraw()));
        }

        @Override
        public void close() {
            if (closed) {
                return; // idempotent
            }
            closed = true;
            leave(projectId, conn);
        }
    }
}
