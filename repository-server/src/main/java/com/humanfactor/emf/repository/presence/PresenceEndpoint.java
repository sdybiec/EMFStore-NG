package com.humanfactor.emf.repository.presence;

import java.util.List;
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

    private final PresenceHub hub;
    private final String projectId;
    private final String username;
    private final String connectionId;

    private volatile Session session;
    private volatile PresenceHub.Registration registration;

    public PresenceEndpoint(PresenceHub hub, String projectId, String username, String connectionId) {
        this.hub = hub;
        this.projectId = projectId;
        this.username = username;
        this.connectionId = connectionId;
    }

    @OnWebSocketOpen
    public void onOpen(Session session) {
        this.session = session;
        this.registration = hub.join(projectId, connectionId, username, this::sendSnapshot);
    }

    @OnWebSocketMessage
    public void onMessage(String text) {
        PresenceHub.Registration reg = registration;
        if (reg == null) {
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
    }

    /** The hub {@link PresenceHub.Sink}: encode and async-send a peer snapshot (non-blocking). */
    private void sendSnapshot(List<PresencePeer> peers) {
        rawSend(PresenceWire.present(peers));
    }

    private void rawSend(String text) {
        Session s = session;
        if (s != null && s.isOpen()) {
            s.sendText(text, Callback.NOOP); // async, best-effort — a failed/slow send never blocks the hub
        }
    }
}
