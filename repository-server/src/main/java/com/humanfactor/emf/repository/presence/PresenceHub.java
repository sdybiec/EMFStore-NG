package com.humanfactor.emf.repository.presence;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * The server-side registry of who is present in each project (design note {@code presence-websocket-channel.md}) —
 * ephemeral awareness, <b>never persisted, never audited</b>, and off the commit critical section. A connection
 * {@linkplain #join joins} a project (after the endpoint has authorized READ), announces where it is editing, and
 * receives — like every other connection in that project — a full peer {@linkplain Sink#present snapshot} on each
 * change. A connection that stops sending frames is expired after a TTL, so a half-open socket fades out.
 *
 * <p>Purely in-memory and dependency-free (core only): the Jetty {@code PresenceEndpoint} adapts each WebSocket to a
 * {@link Registration} and a {@link Sink}; this class owns none of the transport. Thread-safe — Jetty delivers socket
 * callbacks on many threads — and a {@link Sink} must be <b>non-blocking</b> (a slow client never stalls the hub or
 * another peer), mirroring the version-event fan-out's {@code offer}-and-move-on rule.
 *
 * <p><b>Fleet fan-out.</b> Given a {@link PresenceRelay} other than {@link PresenceRelay#none()}, a hub also publishes
 * each node-level change (a user's PRESENT/ABSENT in a project) to peer nodes and merges the ones it receives into a
 * per-project <em>remote</em> view, so a user connected to one node is visible to peers on another. Remote peers carry
 * the same TTL as local ones, so a peer whose node goes silent (a crash, a lost update) fades out; the client
 * heartbeat's periodic re-announce republishes PRESENT and keeps a live remote peer warm. Snapshots merge local and
 * remote peers and collapse a user present on more than one node to a single entry. Off the fleet (the default relay)
 * the remote view stays empty and behaviour is exactly the single-node one.
 */
public final class PresenceHub {

    /** One connection's outbound: deliver a peer snapshot. Must not block — bound/drop inside the implementation. */
    @FunctionalInterface
    public interface Sink {
        void present(List<PresencePeer> peers);

        /**
         * Close the underlying transport for this connection — used when the hub {@linkplain #disconnect drops} a peer
         * whose READ was revoked, so the socket is actually severed (the client then reconnects, re-handshakes, and is
         * denied). A no-op for non-transport sinks (e.g. a test capturing sink).
         */
        default void close() {
        }
    }

    private static final class Connection {
        final String username;
        final Sink sink;
        volatile PresencePeer peer; // null until the client announces a node (connected but not "at" anything)
        volatile long lastSeenMillis;

        Connection(String username, Sink sink, long now) {
            this.username = username;
            this.sink = sink;
            this.lastSeenMillis = now;
        }
    }

    /** A peer present on another node, as last relayed. Its TTL runs on the relayed updates, not on a local socket. */
    private static final class RemotePeer {
        final PresencePeer peer;
        volatile long lastSeenMillis;

        RemotePeer(PresencePeer peer, long now) {
            this.peer = peer;
            this.lastSeenMillis = now;
        }
    }

    private final long ttlMillis;
    private final LongSupplier clock;
    private final PresenceRelay relay;
    private final String nodeId;
    private final PresenceRelay.Subscription relaySubscription;
    private final Map<String, Map<String, Connection>> byProject = new ConcurrentHashMap<>(); // project → connId → conn
    // project → (origin + NUL + username) → remote peer relayed from a peer node
    private final Map<String, Map<String, RemotePeer>> remoteByProject = new ConcurrentHashMap<>();

    /**
     * One lock per project, guarding <b>compute-and-deliver</b> of a snapshot as a single step.
     *
     * <p>A snapshot is <em>absolute</em> — the client applies it with {@code PresenceRegistry.replace}, so a snapshot
     * delivered out of order does not merely arrive late, it <b>undoes</b> a newer one and nothing re-sends. Without
     * this lock two threads race: a local announce (a Jetty socket thread) and the relayed announce of a peer on
     * another node (the relay thread) each compute a view and then deliver it, and the interleaving
     * compute&nbsp;A → compute&nbsp;B → deliver&nbsp;B → deliver&nbsp;A leaves every connection holding A's older
     * view permanently. Observed as {@code [] → [ana, bob] → [ana]} in the client's snapshot history, in both
     * directions, and load-dependent because load widens the window.
     *
     * <p>Held across {@code sink.present}, which the {@link Sink} contract already requires to be non-blocking.
     */
    private final Map<String, Object> broadcastLocks = new ConcurrentHashMap<>();

    private Object broadcastLock(String projectId) {
        return broadcastLocks.computeIfAbsent(projectId, k -> new Object());
    }

    /** A single-node hub expiring a silent connection after 30&nbsp;s, on the wall clock. */
    public PresenceHub() {
        this(Duration.ofSeconds(30), System::currentTimeMillis);
    }

    /** A single-node hub with an explicit TTL/clock (the default relay — no cross-node fan-out). */
    public PresenceHub(Duration ttl, LongSupplier clock) {
        this(ttl, clock, PresenceRelay.none(), "local");
    }

    /**
     * A hub joined to the fleet over {@code relay}, identified as {@code nodeId} (used to ignore its own relayed
     * updates). {@link PresenceRelay#none()} with any id is a single-node hub.
     */
    public PresenceHub(Duration ttl, LongSupplier clock, PresenceRelay relay, String nodeId) {
        this.ttlMillis = Objects.requireNonNull(ttl, "ttl").toMillis();
        this.clock = Objects.requireNonNull(clock, "clock");
        this.relay = Objects.requireNonNull(relay, "relay");
        this.nodeId = Objects.requireNonNull(nodeId, "nodeId");
        this.relaySubscription = relay.subscribe(this::onRemote);
    }

    /**
     * Register a connection in a project (the endpoint calls this only after authorizing READ). The newcomer is
     * immediately handed the project's current snapshot; existing peers are unaffected until it announces.
     */
    public Registration join(String projectId, String connectionId, String username, Sink sink) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(connectionId, "connectionId");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(sink, "sink");
        Connection connection = new Connection(username, sink, clock.getAsLong());
        byProject.computeIfAbsent(projectId, k -> new ConcurrentHashMap<>()).put(connectionId, connection);
        synchronized (broadcastLock(projectId)) {
            sink.present(snapshot(projectId)); // hand the newcomer the current view, ordered against any broadcast
        }
        return new Registration(projectId, connectionId, connection);
    }

    /** The current live peers of a project — local and remote merged, sorted by username, deduped, TTL-pruned. */
    public List<PresencePeer> snapshot(String projectId) {
        Objects.requireNonNull(projectId, "projectId");
        long now = clock.getAsLong();
        Map<String, PresencePeer> byUser = new TreeMap<>(); // sorted by username; local wins over remote on a tie
        Map<String, Connection> conns = byProject.get(projectId);
        if (conns != null) {
            conns.values().removeIf(c -> now - c.lastSeenMillis >= ttlMillis);
            for (Connection c : conns.values()) {
                if (c.peer != null) {
                    byUser.put(c.username, c.peer);
                }
            }
        }
        Map<String, RemotePeer> remotes = remoteByProject.get(projectId);
        if (remotes != null) {
            remotes.values().removeIf(r -> now - r.lastSeenMillis >= ttlMillis);
            for (RemotePeer r : remotes.values()) {
                byUser.putIfAbsent(r.peer.username(), r.peer); // a local presence of the same user takes precedence
            }
        }
        return List.copyOf(byUser.values());
    }

    /** Drop every connection of {@code username} in {@code projectId} (a READ revocation), closing their sockets. */
    public void disconnect(String projectId, String username) {
        Map<String, Connection> conns = byProject.get(projectId);
        if (conns == null) {
            return;
        }
        List<Connection> dropped = new ArrayList<>();
        conns.values().removeIf(c -> {
            if (c.username.equals(username)) {
                dropped.add(c);
                return true;
            }
            return false;
        });
        if (dropped.isEmpty()) {
            return;
        }
        for (Connection c : dropped) {
            try {
                c.sink.close(); // sever the socket so the client learns it was revoked
            } catch (RuntimeException ignored) {
                // best-effort — a failed close must not stop the rest
            }
        }
        broadcast(projectId); // the remaining peers lose the revoked one
        publishLocalState(projectId, username); // tell peer nodes the user is gone from here
    }

    /** Detach from the relay (idempotent). The relay's own lifecycle — e.g. the JDBC tail poller — is closed by its
     * owner. */
    public void close() {
        relaySubscription.close();
    }

    private void broadcast(String projectId) {
        synchronized (broadcastLock(projectId)) {
            List<PresencePeer> snapshot = snapshot(projectId);
            Map<String, Connection> conns = byProject.get(projectId);
            if (conns == null) {
                return;
            }
            for (Connection c : conns.values()) {
                c.sink.present(snapshot); // non-blocking by contract; the endpoint bounds/drops on its side
            }
        }
    }

    /** A relayed update from a peer node: apply it to the remote view and rebroadcast only if the view changed. */
    private void onRemote(PresenceUpdate update) {
        if (nodeId.equals(update.origin())) {
            return; // our own echo — we already know our local peers
        }
        Map<String, RemotePeer> remotes =
                remoteByProject.computeIfAbsent(update.projectId(), k -> new ConcurrentHashMap<>());
        // NUL as the separator: it cannot occur in an origin or a username, so the composed key is
        // unambiguous. Written as the escape rather than a raw byte — a literal NUL makes this file
        // `data` to file(1) and *binary* to grep, so every text tool silently skips it.
        String key = update.origin() + '\u0000' + update.username();
        boolean changed;
        if (update.kind() == PresenceUpdate.Kind.PRESENT) {
            PresencePeer incoming = update.peer();
            RemotePeer existing = remotes.get(key);
            if (existing != null && existing.peer.equals(incoming)) {
                existing.lastSeenMillis = clock.getAsLong(); // a keepalive republish — refresh TTL, view unchanged
                changed = false;
            } else {
                remotes.put(key, new RemotePeer(incoming, clock.getAsLong()));
                changed = true;
            }
        } else {
            changed = remotes.remove(key) != null;
        }
        if (changed) {
            broadcast(update.projectId());
        }
    }

    /** Publish this node's current truth for {@code username} in {@code projectId} to peer nodes (a no-op off the
     * fleet). PRESENT with a representative peer if the user still has any local peer here, else ABSENT. */
    private void publishLocalState(String projectId, String username) {
        if (relay == PresenceRelay.none()) {
            return; // fast path: nothing to relay to
        }
        PresencePeer representative = null;
        Map<String, Connection> conns = byProject.get(projectId);
        if (conns != null) {
            for (Connection c : conns.values()) {
                if (c.username.equals(username) && c.peer != null) {
                    representative = c.peer;
                    break;
                }
            }
        }
        relay.publish(representative != null
                ? PresenceUpdate.present(nodeId, projectId, representative)
                : PresenceUpdate.absent(nodeId, projectId, username));
    }

    /**
     * A connection's handle into the hub. The endpoint drives it from the socket's message/close callbacks; each call
     * refreshes the connection's TTL. Idempotent {@link #close()}.
     */
    public final class Registration {
        private final String projectId;
        private final String connectionId;
        private final Connection connection;

        private Registration(String projectId, String connectionId, Connection connection) {
            this.projectId = projectId;
            this.connectionId = connectionId;
            this.connection = connection;
        }

        /** The user is now editing at {@code structureNode} (since {@code since}); rebroadcast the project view. */
        public void announce(String structureNode, java.time.Instant since) {
            connection.peer = new PresencePeer(connection.username, structureNode, since);
            connection.lastSeenMillis = clock.getAsLong();
            broadcast(projectId);
            publishLocalState(projectId, connection.username);
        }

        /** The user is no longer at any node (channel stays open); rebroadcast. */
        public void withdraw() {
            connection.peer = null;
            connection.lastSeenMillis = clock.getAsLong();
            broadcast(projectId);
            publishLocalState(projectId, connection.username);
        }

        /** A keepalive: refresh the TTL without changing the view (no local rebroadcast); republishes to peer nodes so
         * a remote TTL for this still-present user stays warm. */
        public void touch() {
            connection.lastSeenMillis = clock.getAsLong();
            publishLocalState(projectId, connection.username);
        }

        /** Remove this connection and rebroadcast the (possibly smaller) view. Idempotent. */
        public void close() {
            Map<String, Connection> conns = byProject.get(projectId);
            if (conns != null && conns.remove(connectionId, connection)) {
                broadcast(projectId);
                publishLocalState(projectId, connection.username); // another connection of the user may keep them here
            }
        }
    }
}
