package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.time.Instant;
import java.util.List;

/**
 * One frame of the presence wire protocol (design note {@code presence-websocket-channel.md}) — the ephemeral,
 * bidirectional awareness channel a WebSocket will carry. A {@link PresenceCodec} maps each frame to/from the JSON
 * text sent over the socket. The frames are deliberately tiny: presence pushes identity + a structure-node pointer +
 * a timestamp, never model content (the "push pointers, never payloads" rule the version-event channel already
 * follows).
 *
 * <p>Directionality is by role, not enforced by the type: {@link Announce}, {@link Withdraw} and {@link Ping} flow
 * client→server; {@link Present} and {@link Pong} flow server→client. The server owns the username, so it never
 * appears on a client→server {@link Announce} — it is stamped onto the {@link Present} peers from the authenticated
 * session.
 */
public sealed interface PresenceFrame
        permits PresenceFrame.Announce, PresenceFrame.Withdraw, PresenceFrame.Ping,
                PresenceFrame.Present, PresenceFrame.Pong {

    /** client→server: "I am editing at this structure node, since this time." No username — the server owns it. */
    record Announce(ModelElementId structureNode, Instant since) implements PresenceFrame {
        public Announce {
            if (structureNode == null) {
                throw new IllegalArgumentException("structureNode");
            }
            if (since == null) {
                throw new IllegalArgumentException("since");
            }
        }
    }

    /** client→server: "I am no longer at any node" (the channel stays open; a clean close also withdraws). */
    record Withdraw() implements PresenceFrame {}

    /** client→server: keepalive. */
    record Ping() implements PresenceFrame {}

    /** server→client: the current live view of a project's peers (a full snapshot, sent on every change). */
    record Present(List<Presence> peers) implements PresenceFrame {
        public Present {
            peers = List.copyOf(peers);
        }
    }

    /** server→client: keepalive response. */
    record Pong() implements PresenceFrame {}
}
