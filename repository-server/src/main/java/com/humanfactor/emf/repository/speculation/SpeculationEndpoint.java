package com.humanfactor.emf.repository.speculation;

import com.humanfactor.emf.repository.server.ChannelReauthorization;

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
 * One WebSocket connection's speculation endpoint (offline-client spec §10.6) — the speculative-shadow counterpart of
 * {@code PresenceEndpoint}. Created by {@link SpeculationWebSocketServlet} only after READ has been authorized, so by
 * the time it opens the {@code username} and {@code projectId} are trusted.
 *
 * <h2>A malformed frame is refused, not ignored</h2>
 * The presence endpoint drops a junk frame and moves on, because presence is advisory and the next absolute snapshot
 * repairs the view. Here the frames are increments, so a dropped one leaves every peer previewing an edit that is
 * silently incomplete. So every path that does not relay a frame instead calls
 * {@link SpeculationHub.Registration#refuse}, which tells the peers to drop that preview. The invariant is: this
 * endpoint never discards a frame without saying so.
 */
@WebSocket
public final class SpeculationEndpoint {

    /** Bounded outbound queue: a slow client that falls this far behind drops its oldest queued frames. */
    private static final int MAX_QUEUED_SENDS = 64;

    /**
     * The largest speculative frame the server will relay, in characters of JSON.
     *
     * <p>Speculation is a peer's edit forming keystroke by keystroke, not a bulk change: 64&nbsp;KiB is already far
     * more than a typing burst, and an editor with a genuinely large change should abandon its preview and let the
     * commit carry it. The cap bounds what one editor can make the server fan out to every other editor in the
     * project — a cost multiplied by the peer count, which is why it is capped on the way in rather than per-socket on
     * the way out.
     *
     * <p>Checked against the raw text <em>before</em> parsing, so an oversize frame never reaches the JSON parser.
     */
    public static final int MAX_FRAME_CHARS = 64 * 1024;

    private final SpeculationHub hub;
    private final String projectId;
    private final String username;
    private final String connectionId;

    // Serializes outbound frames on one thread (a WebSocket forbids overlapping sends), with a bounded,
    // drop-oldest queue so a slow client never blocks the hub or its peers.
    //
    // Drop-oldest is the right policy even though a dropped frame here costs more than a dropped presence snapshot:
    // the alternatives are worse. Blocking stalls the hub and every other editor; drop-newest strands the preview at
    // an arbitrary older point with no later frame to expose the gap. Dropping the oldest guarantees the receiver's
    // next frame carries a non-successor seq, which is precisely the signal that makes it drop the preview.
    private final ThreadPoolExecutor outbound = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_QUEUED_SENDS), sender(), new ThreadPoolExecutor.DiscardOldestPolicy());

    private final ChannelReauthorization live; // null ⇒ no re-authorization (tests without an authorizer)
    private volatile Session session;
    private volatile SpeculationHub.Registration registration;

    public SpeculationEndpoint(SpeculationHub hub, String projectId, String username, String connectionId) {
        this(hub, projectId, username, connectionId, null);
    }

    /**
     * As above, plus the check that keeps this socket honest after the handshake — the same mechanism the presence
     * endpoint uses, for the same reason: {@code SessionManager} expires lazily, so nothing announces a dead session,
     * and a socket admitted an hour ago would otherwise go on broadcasting this user's uncommitted edits long after
     * they were logged out. {@code null} disables it.
     */
    public SpeculationEndpoint(SpeculationHub hub, String projectId, String username, String connectionId,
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
        this.registration = hub.join(projectId, connectionId, username, new SpeculationHub.Sink() {
            @Override
            public void frame(String json) {
                rawSend(json);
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
            s.close(1008, "speculation access revoked", Callback.NOOP); // 1008 = policy violation
        }
    }

    @OnWebSocketMessage
    public void onMessage(String text) {
        SpeculationHub.Registration reg = registration;
        if (reg == null) {
            return;
        }
        if (live != null && !live.stillAuthorized()) {
            // The session expired, was logged out, or the user was revoked wholesale. Leave the hub first (which
            // tells the peers to drop this user's preview), then sever — the order the revocation path uses.
            closeRegistration();
            closeSocket();
            return;
        }
        if (text.length() > MAX_FRAME_CHARS) {
            reg.refuse(); // too large to relay, and the peers must not be left one frame behind in silence
            return;
        }
        SpeculationWire.ClientFrame frame;
        try {
            frame = SpeculationWire.parseClient(text);
        } catch (RuntimeException malformed) {
            reg.refuse(); // junk is not ignorable here: the peers were relying on the frame that did not arrive
            return;
        }
        if (frame instanceof SpeculationWire.Speculate speculate) {
            reg.speculate(speculate.seq(), speculate.ops());
        } else if (frame instanceof SpeculationWire.Abandon) {
            reg.abandon();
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
        SpeculationHub.Registration reg = registration;
        if (reg != null) {
            reg.close(); // broadcasts abandoned, so a crashed editor leaves no preview standing
        }
        outbound.shutdownNow(); // stop draining; queued frames for a gone socket are moot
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
            Thread thread = new Thread(runnable, "vellum-speculation-out");
            thread.setDaemon(true);
            return thread;
        };
    }
}
