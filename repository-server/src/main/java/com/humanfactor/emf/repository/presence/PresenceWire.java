package com.humanfactor.emf.repository.presence;

import com.humanfactor.emf.repository.transport.Json;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The server side of the presence wire protocol (design note {@code presence-websocket-channel.md}): parse the
 * client→server frames and format the server→client ones, over the transport-layer {@link Json}. It is the server's
 * counterpart to the kit's {@code PresenceCodec}; the two are independent implementations of one contract — the same
 * split the version-event channel uses (each side hand-rolls JSON over the shared {@code Json}), pinned by the Jetty
 * integration test. Kept off the servlet layer so it is pure and unit-testable without a container.
 *
 * <p>The server owns the username, so it appears only on outgoing {@code present} peers — never parsed from an
 * incoming {@code announce}. An unknown or malformed frame is rejected with {@link IllegalArgumentException}.
 */
public final class PresenceWire {

    private PresenceWire() {
    }

    /** A parsed client→server frame. */
    public sealed interface ClientFrame permits Announce, Withdraw, Ping {}

    /** "I am editing at {@code structureNode}, since {@code since}." */
    public record Announce(String structureNode, Instant since) implements ClientFrame {}

    /** "I am no longer at any node." */
    public record Withdraw() implements ClientFrame {}

    /** Keepalive. */
    public record Ping() implements ClientFrame {}

    /** Parse an inbound client frame, or throw if it is not a well-formed one. */
    public static ClientFrame parseClient(String json) {
        Map<String, Object> m = Json.parseObject(json);
        Object type = m.get("t");
        if (!(type instanceof String t)) {
            throw new IllegalArgumentException("presence frame missing string 't'");
        }
        switch (t) {
            case "announce":
                return new Announce(str(m, "node"), instant(m, "since"));
            case "withdraw":
                return new Withdraw();
            case "ping":
                return new Ping();
            default:
                throw new IllegalArgumentException("unexpected client presence frame: " + t);
        }
    }

    /** Format a {@code present} snapshot frame for the client. */
    public static String present(List<PresencePeer> peers) {
        List<Object> encoded = new ArrayList<>();
        for (PresencePeer p : peers) {
            encoded.add(Json.obj(
                    "user", p.username(),
                    "node", p.structureNode(),
                    "since", p.since().toString()));
        }
        return Json.write(Json.obj("t", "present", "peers", encoded));
    }

    /** Format a {@code pong} keepalive response. */
    public static String pong() {
        return Json.write(Json.obj("t", "pong"));
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("presence frame field '" + key + "' must be a string");
        }
        return s;
    }

    private static Instant instant(Map<String, Object> m, String key) {
        try {
            return Instant.parse(str(m, key));
        } catch (RuntimeException badTimestamp) {
            throw new IllegalArgumentException("presence frame field '" + key + "' is not an ISO-8601 instant");
        }
    }
}
