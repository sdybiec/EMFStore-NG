package com.humanfactor.emf.repository.speculation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The server-side fan-out of uncommitted operations between the editors of one project (offline-client spec §10.6) —
 * the speculative-shadow counterpart of {@code PresenceHub}. A connection {@linkplain #join joins} after the endpoint
 * has authorized READ, pushes the operations of its in-progress edit, and receives its peers'. Nothing is persisted,
 * acknowledged, queued durably or audited: an abandoned edit leaves no trace, which is §10.6's promise and the reason
 * none of this touches the commit path.
 *
 * <h2>How this differs from the presence hub, which is the interesting part</h2>
 * Presence broadcasts an <b>absolute snapshot</b> computed from hub state, so a lost frame is replaced by the next one
 * and a TTL heals whatever is left. Speculation <b>relays increments</b> it does not store. Three consequences shape
 * this class:
 *
 * <ul>
 *   <li><b>No TTL, because there is nothing to expire.</b> A hub that kept no copy of a peer's edit cannot re-send it,
 *       so a half-open socket cannot be healed by waiting — it is healed by {@link Registration#close} telling the
 *       peers to drop that preview. A crashed editor must not leave a preview standing.</li>
 *   <li><b>Stream numbers pass through unchanged.</b> Renumbering at the hub would make every stream look contiguous
 *       to the receiver and hide a gap that happened upstream, which is the one thing the numbers exist to expose.</li>
 *   <li><b>A refusal is broadcast, not swallowed.</b> {@link Registration#refuse} exists because dropping an
 *       over-large or malformed frame silently would leave every peer holding a preview that is one edit behind with
 *       nothing to tell them. Refusing fails closed: the preview is dropped, and the peer's next commit is what
 *       restores the truth.</li>
 * </ul>
 *
 * <h2>Node-local, deliberately</h2>
 * There is no relay seam here, unlike presence's {@code PresenceRelay}. The fleet-wide presence binding publishes each
 * change into a shared {@code presence_updates} table; putting uncommitted model content in a database table would
 * break both of §10.6's load-bearing properties at once — "never persisted" and "abandoned leaves no trace" — and it
 * would do so in the durable store, where the trace is exactly what a trace is for. So peers on another node see each
 * other's presence and not each other's previews. That is a real limitation of a multi-node deployment, and the
 * alternative is worse.
 *
 * <p>Thread-safe (Jetty delivers socket callbacks on many threads), and a {@link Sink} must be <b>non-blocking</b>:
 * one slow editor must never stall the hub or another editor, exactly as in the presence fan-out.
 */
public final class SpeculationHub {

    /** One connection's outbound: deliver one already-formatted frame. Must not block — bound/drop inside. */
    @FunctionalInterface
    public interface Sink {
        void frame(String json);

        /** Close the underlying transport (a READ revocation). A no-op for non-transport sinks. */
        default void close() {
        }
    }

    private static final class Connection {
        final String username;
        final Sink sink;
        volatile boolean speculating; // true once this connection has sent a frame that peers may be previewing

        Connection(String username, Sink sink) {
            this.username = username;
            this.sink = sink;
        }
    }

    private final Map<String, Map<String, Connection>> byProject = new ConcurrentHashMap<>(); // project → connId → conn

    /**
     * Register a connection in a project (the endpoint calls this only after authorizing READ).
     *
     * <p>Unlike presence there is nothing to hand a newcomer: the hub keeps no copy of any peer's in-flight edit, so a
     * late joiner has no preview to catch up on and starts seeing previews from the next frame. A peer mid-edit when
     * the newcomer arrives therefore shows nothing until its next frame — whose {@code seq} will not be 1, so the
     * newcomer's gap rule correctly refuses to show half an edit, and the peer's commit is what makes the change
     * visible. Accepted rather than fixed: catching a late joiner up would mean the hub storing uncommitted content.
     */
    public Registration join(String projectId, String connectionId, String username, Sink sink) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(connectionId, "connectionId");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(sink, "sink");
        Connection connection = new Connection(username, sink);
        byProject.computeIfAbsent(projectId, k -> new ConcurrentHashMap<>()).put(connectionId, connection);
        return new Registration(projectId, connectionId, connection);
    }

    /** How many connections are currently joined to a project (diagnostics and tests). */
    public int connections(String projectId) {
        Map<String, Connection> conns = byProject.get(Objects.requireNonNull(projectId, "projectId"));
        return conns == null ? 0 : conns.size();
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
        boolean wasSpeculating = false;
        for (Connection c : dropped) {
            wasSpeculating |= c.speculating;
            try {
                c.sink.close(); // sever the socket so the client learns it was revoked
            } catch (RuntimeException ignored) {
                // best-effort — a failed close must not stop the rest
            }
        }
        if (wasSpeculating) {
            // The revoked user's peers must not keep previewing an edit nobody is allowed to send any more.
            broadcastExcept(projectId, null, SpeculationWire.abandoned(username));
        }
    }

    /**
     * Send {@code json} to every connection in the project except those of {@code excludeUsername} (pass {@code null}
     * to send to all).
     *
     * <p><b>Exclusion is by username, not by connection</b>, and that choice has a visible consequence. Excluding only
     * the originating socket would relay a user's edit to their own second editor, which sounds like a feature — but a
     * receiver keys previews by origin <em>username</em>, so two of one user's streams would land on one shadow and
     * interleave into a permanent sequence gap: a preview that flickers and never shows anything. Excluding the
     * username makes that unreachable. The cost is that a user with two editors open does not preview their own other
     * window; keying previews by connection id instead would lift it, and is not built.
     */
    private void broadcastExcept(String projectId, String excludeUsername, String json) {
        Map<String, Connection> conns = byProject.get(projectId);
        if (conns == null) {
            return;
        }
        for (Connection c : conns.values()) {
            if (excludeUsername != null && excludeUsername.equals(c.username)) {
                continue;
            }
            c.sink.frame(json); // non-blocking by contract; the endpoint bounds/drops on its side
        }
    }

    /**
     * A connection's handle into the hub. The endpoint drives it from the socket's message/close callbacks.
     * Idempotent {@link #close()}.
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

        /** Relay this connection's next speculative operations to its peers, under the number the client sent. */
        public void speculate(long seq, Object ops) {
            connection.speculating = true;
            broadcastExcept(projectId, connection.username,
                    SpeculationWire.speculated(connection.username, seq, ops));
        }

        /** This connection's editor abandoned: tell the peers to drop the preview. */
        public void abandon() {
            if (!connection.speculating) {
                return; // nothing was ever previewed, so there is nothing to drop and nothing to say
            }
            connection.speculating = false;
            broadcastExcept(projectId, connection.username, SpeculationWire.abandoned(connection.username));
        }

        /**
         * The server refused a frame from this connection (too large, or malformed): drop the peers' preview.
         *
         * <p>Identical effect to {@link #abandon}, separate name on purpose — the caller is saying "I threw away a
         * frame you were relying on", not "the user changed their mind", and the two want to be distinguishable at
         * the call site and in a log.
         */
        public void refuse() {
            abandon();
        }

        /** Remove this connection; its peers drop any preview it had open. Idempotent. */
        public void close() {
            Map<String, Connection> conns = byProject.get(projectId);
            if (conns != null && conns.remove(connectionId, connection)) {
                abandon(); // a crashed or closed editor must not leave a preview standing
            }
        }
    }
}
