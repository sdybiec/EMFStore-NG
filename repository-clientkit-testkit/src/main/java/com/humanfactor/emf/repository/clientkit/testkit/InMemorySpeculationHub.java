package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.realtime.SpeculationChannel;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationCodec;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationFrame;
import com.humanfactor.emf.repository.clientkit.realtime.SpeculationTransport;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * An in-memory speculation fleet: a hub plus the {@link SpeculationTransport}s that join it, for use as the fake half
 * of {@link SpeculationTransportContract} and as the shared double for headless preview tests
 * (offline-client spec §10.6).
 *
 * <p>Like the presence fake beside it this is a real implementation rather than a stub, and it goes through
 * {@link SpeculationCodec} so the fake exercises the same encode/decode the WebSocket binding does instead of passing
 * live objects around. A codec that could not round-trip a frame would fail here too.
 *
 * <p>It also reproduces the two server-side rules that are not the channel's own: a sender never receives its own
 * stream, and <b>exclusion is by username rather than by connection</b> — a user's second editor is excluded too,
 * because a receiver keys previews by origin username and two streams under one name would interleave into a
 * permanent sequence gap. A fake that fanned out by connection would let a contract case pass here and fail against
 * the real hub, which is the one thing a fake must not do.
 *
 * <p>Delivery is synchronous and in-process, a stronger guarantee than the seam promises. That is deliberate and
 * harmless: the contract asserts nothing about delivery, so a fake that always delivers cannot make a case pass that
 * a lossier transport would fail.
 */
public final class InMemorySpeculationHub {

    private final Map<String, List<Conn>> byProject = new LinkedHashMap<>();

    /** A transport that joins this hub as {@code username}. */
    public SpeculationTransport transportFor(String username) {
        return (projectId, sink) -> {
            Conn conn = join(projectId, username, frameJson -> deliver(sink, frameJson));
            return new HubChannel(projectId, conn);
        };
    }

    /**
     * Whether {@code username} has a channel joined to {@code projectId} — the fake's counterpart of the real hub's
     * {@code connections(projectId)}.
     *
     * <p>Exposed because opening a channel is asynchronous by design (the production handshake blocks, so it runs off
     * the caller's thread), which means a test that edits immediately after construction is racing the open rather
     * than exercising the feature. Waiting on this makes the rest of a test about what it is about.
     */
    public synchronized boolean isJoined(String projectId, String username) {
        for (Conn conn : byProject.getOrDefault(projectId, List.of())) {
            if (conn.username.equals(username)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code username} currently has an open stream in {@code projectId} — for a test looking at the hub. */
    public synchronized boolean isSpeculating(String projectId, String username) {
        for (Conn conn : byProject.getOrDefault(projectId, List.of())) {
            if (conn.username.equals(username) && conn.speculating) {
                return true;
            }
        }
        return false;
    }

    private static void deliver(SpeculationTransport.Sink sink, String frameJson) {
        SpeculationFrame frame = SpeculationCodec.decode(frameJson);
        if (frame instanceof SpeculationFrame.Speculated speculated) {
            sink.speculated(speculated.origin(), speculated.seq(), speculated.ops());
        } else if (frame instanceof SpeculationFrame.Abandoned abandoned) {
            sink.abandoned(abandoned.origin());
        }
    }

    private synchronized Conn join(String projectId, String username, Consumer<String> inbound) {
        Conn conn = new Conn(username, inbound);
        byProject.computeIfAbsent(projectId, key -> new ArrayList<>()).add(conn);
        // Nothing is handed to a newcomer: the hub keeps no copy of any peer's in-flight edit, so there is no view
        // to catch up on. The real hub behaves the same way, for the same reason.
        return conn;
    }

    private synchronized void onFrame(String projectId, Conn conn, String frameJson) {
        SpeculationFrame frame = SpeculationCodec.decode(frameJson);
        if (frame instanceof SpeculationFrame.Speculate speculate) {
            conn.speculating = true;
            broadcastExcept(projectId, conn.username,
                    SpeculationCodec.encode(new SpeculationFrame.Speculated(
                            conn.username, speculate.seq(), speculate.ops())));
        } else if (frame instanceof SpeculationFrame.Abandon) {
            abandon(projectId, conn);
        }
    }

    private synchronized void abandon(String projectId, Conn conn) {
        if (!conn.speculating) {
            return; // nothing was previewed, so there is nothing to drop and nothing to say
        }
        conn.speculating = false;
        broadcastExcept(projectId, conn.username,
                SpeculationCodec.encode(new SpeculationFrame.Abandoned(conn.username)));
    }

    private synchronized void leave(String projectId, Conn conn) {
        List<Conn> conns = byProject.get(projectId);
        if (conns != null && conns.remove(conn)) {
            abandon(projectId, conn); // a closed editor must not leave a preview standing
        }
    }

    private void broadcastExcept(String projectId, String excludeUsername, String frame) {
        for (Conn conn : List.copyOf(byProject.getOrDefault(projectId, List.of()))) {
            if (!conn.username.equals(excludeUsername)) {
                conn.inbound.accept(frame);
            }
        }
    }

    /** One joined client. */
    private static final class Conn {
        private final String username;
        private final Consumer<String> inbound;
        private volatile boolean speculating;

        Conn(String username, Consumer<String> inbound) {
            this.username = username;
            this.inbound = inbound;
        }
    }

    /**
     * Owns the stream numbering, exactly as the WebSocket channel does: the first frame of a stream is 1, an abandon
     * ends the stream so the next frame starts again at 1, and no caller can choose a number.
     */
    private final class HubChannel implements SpeculationChannel {
        private final String projectId;
        private final Conn conn;
        private long seq;
        private boolean closed;

        HubChannel(String projectId, Conn conn) {
            this.projectId = projectId;
            this.conn = conn;
        }

        @Override
        public void speculate(List<AbstractOperation> ops) {
            if (ops == null || ops.isEmpty()) {
                throw new IllegalArgumentException("a speculation frame must carry at least one operation");
            }
            onFrame(projectId, conn, SpeculationCodec.encode(new SpeculationFrame.Speculate(++seq, ops)));
        }

        @Override
        public void abandon() {
            if (seq == 0) {
                return; // no stream is open
            }
            seq = 0;
            onFrame(projectId, conn, SpeculationCodec.encode(new SpeculationFrame.Abandon()));
        }

        @Override
        public void close() {
            if (closed) {
                return; // idempotent
            }
            closed = true;
            abandon();
            leave(projectId, conn);
        }
    }
}
