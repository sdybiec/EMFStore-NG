package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The production {@link SpeculationTransport} over a remote HTTP server (offline-client spec §10.6): a WebSocket to
 * {@code /speculation/{projectId}} through {@link RepositoryHttpClient#openSpeculationChannel}, framed with the
 * {@link SpeculationCodec}. The speculative-shadow counterpart of {@link WebSocketPresenceTransport} — the difference
 * from an in-memory double is only where the frames travel.
 *
 * <h2>No heartbeat, and a reconnect resets rather than resumes</h2>
 * The presence transport pings so that a quiet user does not keep dropping out of the hub's TTL. There is no TTL here
 * — the speculation hub keeps no per-peer state to expire — so a quiet socket costs nothing to let the server's idle
 * timeout close; the reconnect is transparent and nothing is lost that was not already lost.
 *
 * <p>What a reconnect must <em>not</em> do is resume. A presence channel re-announces its position on a fresh socket
 * and the view heals, because a snapshot is absolute. A speculative stream is a sequence of increments: continuing it
 * across a reconnect would deliver {@code seq} n+1 to peers that never received n, and the peers' own gap rule would
 * then correctly refuse the rest of the edit — a preview that stops updating with nothing to say why. So this
 * transport does the opposite of healing: on reconnect it ends its own outbound stream (the next
 * {@link SpeculationChannel#speculate} starts again at 1) and calls {@link SpeculationTransport.Sink#reset} so every
 * inbound preview is dropped. A reconnect is a clean slate in both directions.
 */
public final class WebSocketSpeculationTransport implements SpeculationTransport {

    private final RepositoryHttpClient client;

    public WebSocketSpeculationTransport(RepositoryHttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public SpeculationChannel open(String projectId, Sink sink) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(sink, "sink");
        return new WebSocketChannel(projectId, sink);
    }

    private final class WebSocketChannel implements SpeculationChannel {

        private final RepositoryHttpClient.PresenceConnection connection;
        private final Sink sink;
        private final AtomicLong seq = new AtomicLong(); // 0 ⇒ no stream open; the first frame of a stream is 1

        WebSocketChannel(String projectId, Sink sink) {
            this.sink = sink;
            // openSpeculationChannel connects synchronously; onText/onReconnect fire on the connection's threads.
            this.connection = client.openSpeculationChannel(projectId, this::onFrame, this::onReconnect);
        }

        private void onFrame(String frameJson) {
            SpeculationFrame frame;
            try {
                frame = SpeculationCodec.decode(frameJson);
            } catch (RuntimeException malformed) {
                // A frame we cannot decode is a frame the peer's stream will be missing, so the honest response is to
                // drop every preview rather than wait for the gap rule to notice one stream at a time. The origin is
                // exactly what an undecodable frame does not reliably tell us.
                sink.reset();
                return;
            }
            if (frame instanceof SpeculationFrame.Speculated speculated) {
                sink.speculated(speculated.origin(), speculated.seq(), speculated.ops());
            } else if (frame instanceof SpeculationFrame.Abandoned abandoned) {
                sink.abandoned(abandoned.origin());
            }
            // Speculate/Abandon are client→server shapes and never arrive here; a server sending one is junk, and
            // ignoring it is right — it says nothing about any peer's stream.
        }

        private void onReconnect() {
            seq.set(0);   // our own stream cannot continue across the gap; the next speculate starts a new one
            sink.reset(); // and every inbound preview is from before the gap
        }

        @Override
        public void speculate(List<AbstractOperation> ops) {
            Objects.requireNonNull(ops, "ops");
            if (ops.isEmpty()) {
                throw new IllegalArgumentException("a speculation frame must carry at least one operation");
            }
            connection.send(SpeculationCodec.encode(
                    new SpeculationFrame.Speculate(seq.incrementAndGet(), ops)));
        }

        @Override
        public void abandon() {
            if (seq.getAndSet(0) == 0) {
                return; // no stream is open, so there is nothing for the peers to drop
            }
            connection.send(SpeculationCodec.encode(new SpeculationFrame.Abandon()));
        }

        @Override
        public void close() {
            abandon();         // tell the peers before the socket goes, rather than relying on the server noticing
            connection.close();
        }
    }
}
