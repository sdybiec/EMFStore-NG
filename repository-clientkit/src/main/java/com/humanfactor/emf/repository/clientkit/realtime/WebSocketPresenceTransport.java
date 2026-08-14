package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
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
 */
public final class WebSocketPresenceTransport implements PresenceTransport {

    private final RepositoryHttpClient client;

    public WebSocketPresenceTransport(RepositoryHttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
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
        private volatile ModelElementId currentNode; // null ⇒ withdrawn / not at any node
        private volatile Instant since;

        WebSocketChannel(String projectId, Consumer<List<Presence>> onPresence) {
            this.onPresence = onPresence;
            // openPresenceChannel connects synchronously; onText/onReconnect fire on the connection's threads.
            this.connection = client.openPresenceChannel(projectId, this::onFrame, this::onReconnect);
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
            connection.close();
        }
    }
}
