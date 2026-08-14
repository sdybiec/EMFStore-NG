package com.humanfactor.emf.repository.presence;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    private final long ttlMillis;
    private final LongSupplier clock;
    private final Map<String, Map<String, Connection>> byProject = new ConcurrentHashMap<>(); // project → connId → conn

    /** A hub expiring a silent connection after 30&nbsp;s, on the wall clock. */
    public PresenceHub() {
        this(Duration.ofSeconds(30), System::currentTimeMillis);
    }

    public PresenceHub(Duration ttl, LongSupplier clock) {
        this.ttlMillis = Objects.requireNonNull(ttl, "ttl").toMillis();
        this.clock = Objects.requireNonNull(clock, "clock");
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
        sink.present(snapshot(projectId)); // hand the newcomer the current view
        return new Registration(projectId, connectionId, connection);
    }

    /** The current live peers of a project, sorted by username (prunes expired connections as it reads). */
    public List<PresencePeer> snapshot(String projectId) {
        Map<String, Connection> conns = byProject.get(Objects.requireNonNull(projectId, "projectId"));
        if (conns == null) {
            return List.of();
        }
        long now = clock.getAsLong();
        conns.values().removeIf(c -> now - c.lastSeenMillis >= ttlMillis);
        List<PresencePeer> peers = new ArrayList<>();
        for (Connection c : conns.values()) {
            if (c.peer != null) {
                peers.add(c.peer);
            }
        }
        peers.sort(Comparator.comparing(PresencePeer::username));
        return List.copyOf(peers);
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
    }

    private void broadcast(String projectId) {
        List<PresencePeer> snapshot = snapshot(projectId);
        Map<String, Connection> conns = byProject.get(projectId);
        if (conns == null) {
            return;
        }
        for (Connection c : conns.values()) {
            c.sink.present(snapshot); // non-blocking by contract; the endpoint bounds/drops on its side
        }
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
        }

        /** The user is no longer at any node (channel stays open); rebroadcast. */
        public void withdraw() {
            connection.peer = null;
            connection.lastSeenMillis = clock.getAsLong();
            broadcast(projectId);
        }

        /** A keepalive: refresh the TTL without changing the view (no rebroadcast). */
        public void touch() {
            connection.lastSeenMillis = clock.getAsLong();
        }

        /** Remove this connection and rebroadcast the (possibly smaller) view. Idempotent. */
        public void close() {
            Map<String, Connection> conns = byProject.get(projectId);
            if (conns != null && conns.remove(connectionId, connection)) {
                broadcast(projectId);
            }
        }
    }
}
