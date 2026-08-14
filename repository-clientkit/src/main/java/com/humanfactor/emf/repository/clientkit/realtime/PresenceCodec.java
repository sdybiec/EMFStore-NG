package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.Json;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Encodes and decodes {@link PresenceFrame}s to and from the JSON text sent over the presence WebSocket (design note
 * {@code presence-websocket-channel.md}). Uses the transport-layer {@link Json} reader/writer — the same
 * dependency-free, reflection-free codec the version-event frames use — so an untrusted frame can never drive class
 * loading. A frame with an unknown or missing {@code "t"} type, or a malformed field, is rejected with
 * {@link IllegalArgumentException} rather than silently mis-decoded.
 *
 * <p>Wire shapes:
 * <pre>
 *   {"t":"announce","node":"&lt;id&gt;","since":"&lt;ISO-8601&gt;"}
 *   {"t":"withdraw"}
 *   {"t":"ping"}
 *   {"t":"present","peers":[{"user":"ana","node":"&lt;id&gt;","since":"&lt;ISO-8601&gt;"}, ...]}
 *   {"t":"pong"}
 * </pre>
 */
public final class PresenceCodec {

    private PresenceCodec() {
    }

    /** Serializes a frame to its JSON wire form. */
    public static String encode(PresenceFrame frame) {
        if (frame instanceof PresenceFrame.Announce announce) {
            return Json.write(Json.obj(
                    "t", "announce",
                    "node", announce.structureNode().value(),
                    "since", announce.since().toString()));
        }
        if (frame instanceof PresenceFrame.Withdraw) {
            return Json.write(Json.obj("t", "withdraw"));
        }
        if (frame instanceof PresenceFrame.Ping) {
            return Json.write(Json.obj("t", "ping"));
        }
        if (frame instanceof PresenceFrame.Present present) {
            List<Object> peers = new ArrayList<>();
            for (Presence p : present.peers()) {
                peers.add(Json.obj(
                        "user", p.username(),
                        "node", p.structureNode().value(),
                        "since", p.since().toString()));
            }
            return Json.write(Json.obj("t", "present", "peers", peers));
        }
        if (frame instanceof PresenceFrame.Pong) {
            return Json.write(Json.obj("t", "pong"));
        }
        throw new IllegalArgumentException("unencodable presence frame: " + frame);
    }

    /** Parses a JSON wire frame, or throws {@link IllegalArgumentException} if it is not a well-formed frame. */
    public static PresenceFrame decode(String json) {
        Map<String, Object> m = Json.parseObject(json);
        Object type = m.get("t");
        if (!(type instanceof String t)) {
            throw new IllegalArgumentException("presence frame missing string 't'");
        }
        switch (t) {
            case "announce":
                return new PresenceFrame.Announce(node(m, "node"), instant(m, "since"));
            case "withdraw":
                return new PresenceFrame.Withdraw();
            case "ping":
                return new PresenceFrame.Ping();
            case "present":
                return new PresenceFrame.Present(decodePeers(m.get("peers")));
            case "pong":
                return new PresenceFrame.Pong();
            default:
                throw new IllegalArgumentException("unknown presence frame type: " + t);
        }
    }

    private static List<Presence> decodePeers(Object raw) {
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("present frame 'peers' must be an array");
        }
        List<Presence> peers = new ArrayList<>();
        for (Object element : list) {
            if (!(element instanceof Map<?, ?> peer)) {
                throw new IllegalArgumentException("present frame peer must be an object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> p = (Map<String, Object>) peer;
            peers.add(new Presence(str(p, "user"), node(p, "node"), instant(p, "since")));
        }
        return peers;
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("presence frame field '" + key + "' must be a string");
        }
        return s;
    }

    private static ModelElementId node(Map<String, Object> m, String key) {
        return ModelElementId.fromString(str(m, key));
    }

    private static Instant instant(Map<String, Object> m, String key) {
        try {
            return Instant.parse(str(m, key));
        } catch (RuntimeException badTimestamp) {
            throw new IllegalArgumentException("presence frame field '" + key + "' is not an ISO-8601 instant");
        }
    }
}
