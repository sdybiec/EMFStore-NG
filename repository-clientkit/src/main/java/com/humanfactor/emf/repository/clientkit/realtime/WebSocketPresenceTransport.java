package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The production {@link PresenceTransport} over a remote HTTP server (design note
 * {@code presence-websocket-channel.md}): a WebSocket to {@code /presence/{projectId}} through
 * {@link RepositoryHttpClient#openPresenceChannel}, framed with the {@link PresenceCodec}. It is the presence
 * counterpart of {@link SseCommitNotifier} — the difference from the in-memory double is only where the frames
 * travel.
 *
 * <p>Each {@link PresenceChannel} it opens encodes the local user's announces/withdrawals to the socket and decodes
 * inbound {@code present} snapshots into the {@code onPresence} sink (typically {@code PresenceRegistry::replace}).
 * The channel keeps a stable {@code since} per node (a re-announce is a heartbeat, a new node restamps) and, when the
 * underlying connection reconnects after a drop, re-announces the current position so the peer view heals.
 *
 * <p><b>Heartbeat.</b> An idle presence socket would otherwise be closed by the server's idle timeout (and expired by
 * the hub's TTL), forcing a needless drop/reconnect every idle window. Each channel therefore sends a periodic
 * {@code ping} (default every 20&nbsp;s — safely under the 30&nbsp;s hub TTL and the 60&nbsp;s socket idle) that
 * refreshes both, so a connected-but-quiet user stays present without churn. The server answers {@code pong} and
 * touches the connection.
 */
public final class WebSocketPresenceTransport implements PresenceTransport {

    /** Default heartbeat cadence — under the hub TTL (30s) and the socket idle timeout (60s). */
    public static final Duration DEFAULT_HEARTBEAT = Duration.ofSeconds(20);

    private final RepositoryHttpClient client;
    private final Duration heartbeat;

    public WebSocketPresenceTransport(RepositoryHttpClient client) {
        this(client, DEFAULT_HEARTBEAT);
    }

    /** As {@link #WebSocketPresenceTransport(RepositoryHttpClient)}, with an explicit heartbeat cadence (tests use a
     * short one; a non-positive duration disables the heartbeat). */
    public WebSocketPresenceTransport(RepositoryHttpClient client, Duration heartbeat) {
        this.client = Objects.requireNonNull(client, "client");
        this.heartbeat = Objects.requireNonNull(heartbeat, "heartbeat");
    }

    @Override
    public PresenceChannel open(String projectId, Consumer<List<Presence>> onPresence) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(onPresence, "onPresence");
        return new WebSocketChannel(projectId, onPresence);
    }

    private final class WebSocketChannel implements PresenceChannel {

        private final RepositoryHttpClient.PresenceConnection connection;
        private final Consumer<List<Presence>> onPresence;
        private final ScheduledExecutorService heartbeats; // null ⇒ heartbeat disabled
        private volatile ModelElementId currentNode; // null ⇒ withdrawn / not at any node
        private volatile Instant since;

        WebSocketChannel(String projectId, Consumer<List<Presence>> onPresence) {
            this.onPresence = onPresence;
            // openPresenceChannel connects synchronously; onText/onReconnect fire on the connection's threads.
            this.connection = client.openPresenceChannel(projectId, this::onFrame, this::onReconnect);
            this.heartbeats = startHeartbeat();
        }

        private ScheduledExecutorService startHeartbeat() {
            if (heartbeat.isZero() || heartbeat.isNegative()) {
                return null;
            }
            ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "vellum-presence-heartbeat");
                thread.setDaemon(true);
                return thread;
            });
            long millis = Math.max(1, heartbeat.toMillis());
            scheduler.scheduleWithFixedDelay(this::ping, millis, millis, TimeUnit.MILLISECONDS);
            return scheduler;
        }

        /** Keep the socket (and the hub TTL) alive while idle; a send while disconnected is harmlessly dropped. */
        private void ping() {
            try {
                connection.send(PresenceCodec.encode(new PresenceFrame.Ping()));
            } catch (RuntimeException ignored) {
                // advisory — a failed heartbeat is caught up by the next tick or a reconnect
            }
        }

        private void onFrame(String frameJson) {
            PresenceFrame frame;
            try {
                frame = PresenceCodec.decode(frameJson);
            } catch (RuntimeException malformed) {
                return; // advisory — ignore junk
            }
            if (frame instanceof PresenceFrame.Present present) {
                onPresence.accept(present.peers());
            }
            // Pong is a keepalive ack — nothing to do.
        }

        private void onReconnect() {
            ModelElementId node = currentNode;
            Instant at = since;
            if (node != null && at != null) {
                connection.send(PresenceCodec.encode(new PresenceFrame.Announce(node, at)));
            }
        }

        @Override
        public void announce(ModelElementId structureNode) {
            Objects.requireNonNull(structureNode, "structureNode");
            if (!structureNode.equals(currentNode)) {
                since = Instant.now(); // a move restamps; a re-announce of the same node keeps the original since
                currentNode = structureNode;
            }
            connection.send(PresenceCodec.encode(new PresenceFrame.Announce(structureNode, since)));
        }

        @Override
        public void withdraw() {
            currentNode = null;
            since = null;
            connection.send(PresenceCodec.encode(new PresenceFrame.Withdraw()));
        }

        @Override
        public void close() {
            if (heartbeats != null) {
                heartbeats.shutdownNow();
            }
            connection.close();
        }
    }
}
