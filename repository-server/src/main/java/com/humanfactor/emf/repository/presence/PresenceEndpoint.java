package com.humanfactor.emf.repository.presence;

import com.humanfactor.emf.repository.server.ChannelReauthorization;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;

/**
 * One WebSocket connection's presence endpoint (design note {@code presence-websocket-channel.md}). Created by
 * {@link PresenceWebSocketServlet} only after READ has been authorized, so by the time it opens the {@code username}
 * and {@code projectId} are trusted. It joins the {@link PresenceHub} with a non-blocking {@link PresenceHub.Sink}
 * that async-sends {@code present} snapshots over the socket, drives the {@link PresenceHub.Registration} from inbound
 * frames, and withdraws on close or error.
 *
 * <p>Inbound frames are parsed with {@link PresenceWire}; a malformed frame is dropped, never fatal. Outbound sends
 * are asynchronous ({@link Session#sendText(String, Callback)}), so a slow client never blocks the hub or its peers.
 */
@WebSocket
public final class PresenceEndpoint {

    /** Bounded outbound queue: a slow client that falls this far behind drops its oldest queued snapshots. */
    private static final int MAX_QUEUED_SENDS = 64;

    private final PresenceHub hub;
    private final String projectId;
    private final String username;
    private final String connectionId;

    // Serializes outbound frames on one thread (a WebSocket forbids overlapping sends), with a bounded,
    // drop-oldest queue so a slow client never blocks the hub or its peers — the design note's outbound-queue rule.
    private final ThreadPoolExecutor outbound = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_QUEUED_SENDS), sender(), new ThreadPoolExecutor.DiscardOldestPolicy());

    private final ChannelReauthorization live; // null ⇒ no re-authorization (tests without an authorizer)
    private volatile Session session;
    private volatile PresenceHub.Registration registration;

    public PresenceEndpoint(PresenceHub hub, String projectId, String username, String connectionId) {
        this(hub, projectId, username, connectionId, null);
    }

    /**
     * As above, plus the check that keeps this socket honest after the handshake.
     *
     * <p>A revoked <em>role</em> is pushed — the hub drops the connection and {@link #closeSocket} severs it. A dead
     * <em>session</em> cannot be: {@code SessionManager} expires lazily, so nothing exists to announce it, and a
     * socket admitted an hour ago would go on publishing this user's presence and cursor to their colleagues long
     * after they were logged out. {@code live} re-runs the handshake's own authorization on the client's heartbeat,
     * throttled, and {@code null} disables it (the constructor above, kept for tests that supply no authorizer).
     *
     * @param live the handshake gate, re-runnable; {@code null} to skip re-authorization entirely
     */
    public PresenceEndpoint(PresenceHub hub, String projectId, String username, String connectionId,
                            ChannelReauthorization live) {
        this.hub = hub;
        this.projectId = projectId;
        this.username = username;
        this.connectionId = connectionId;
        this.live = live;
    }

    @OnWebSocketOpen
    public void onOpen(Session session) {
        this.session = session;
        this.registration = hub.join(projectId, connectionId, username, new PresenceHub.Sink() {
            @Override
            public void present(List<PresencePeer> peers) {
                sendSnapshot(peers);
            }

            @Override
            public void close() {
                closeSocket(); // the hub dropped us (READ revoked) — sever the socket
            }
        });
    }

    /** Sever the socket with a policy-violation code, so the client sees a definitive close (not a transient drop). */
    private void closeSocket() {
        Session s = session;
        if (s != null && s.isOpen()) {
            s.close(1008, "presence access revoked", Callback.NOOP); // 1008 = policy violation
        }
    }

    @OnWebSocketMessage
    public void onMessage(String text) {
        PresenceHub.Registration reg = registration;
        if (reg == null) {
            return;
        }
        if (live != null && !live.stillAuthorized()) {
            // The session expired, was logged out, or the user was revoked wholesale. Leave the hub first so the
            // remaining peers stop seeing this user, then sever — the same order the revocation path uses.
            closeRegistration();
            closeSocket();
            return;
        }
        PresenceWire.ClientFrame frame;
        try {
            frame = PresenceWire.parseClient(text);
        } catch (RuntimeException malformed) {
            return; // ignore junk; presence is advisory
        }
        if (frame instanceof PresenceWire.Announce announce) {
            reg.announce(announce.structureNode(), announce.since());
        } else if (frame instanceof PresenceWire.Withdraw) {
            reg.withdraw();
        } else if (frame instanceof PresenceWire.Ping) {
            reg.touch();
            rawSend(PresenceWire.pong());
        }
    }

    @OnWebSocketClose
    public void onClose(int statusCode, String reason) {
        closeRegistration();
    }

    @OnWebSocketError
    public void onError(Throwable cause) {
        closeRegistration();
    }

    private void closeRegistration() {
        PresenceHub.Registration reg = registration;
        if (reg != null) {
            reg.close();
        }
        outbound.shutdownNow(); // stop draining; queued snapshots for a gone socket are moot
    }

    /** The hub {@link PresenceHub.Sink}: enqueue a peer snapshot for the outbound thread (non-blocking for the hub). */
    private void sendSnapshot(List<PresencePeer> peers) {
        rawSend(PresenceWire.present(peers));
    }

    /** Enqueue one frame for the single outbound thread; a WebSocket forbids overlapping sends, so they serialize. */
    private void rawSend(String text) {
        Session s = session;
        if (s == null || !s.isOpen()) {
            return;
        }
        try {
            outbound.execute(() -> blockingSend(text));
        } catch (RejectedExecutionException closing) {
            // the connection is shutting down — drop the frame
        }
    }

    /** Send one frame and wait for it to complete, so the next queued send does not overlap it. */
    private void blockingSend(String text) {
        Session s = session;
        if (s == null || !s.isOpen()) {
            return;
        }
        CountDownLatch sent = new CountDownLatch(1);
        s.sendText(text, Callback.from(sent::countDown, error -> sent.countDown()));
        try {
            sent.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static java.util.concurrent.ThreadFactory sender() {
        return runnable -> {
            Thread thread = new Thread(runnable, "vellum-presence-out");
            thread.setDaemon(true);
            return thread;
        };
    }
}
