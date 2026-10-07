package com.humanfactor.emf.repository.speculation;

import com.humanfactor.emf.repository.transport.Json;
import java.util.Map;

/**
 * The server side of the speculation wire protocol (offline-client spec §10.6): parse the client→server frames and
 * format the server→client ones, over the transport-layer {@link Json}. It is the server's counterpart to the kit's
 * {@code SpeculationCodec}, and the two are deliberately <b>independent implementations of one contract</b> — the same
 * split the presence and version-event channels use, pinned by a Jetty integration test rather than by sharing code.
 *
 * <h2>The operations are relayed uninterpreted, and that is a stated boundary rather than laziness</h2>
 * This class reads the envelope — the frame type and the stream number — and treats the {@code ops} payload as an
 * opaque JSON value: the parsed {@link java.util.List}/{@link Map} tree goes straight back out through
 * {@link #speculated}. It never maps it to {@code AbstractOperation}, which is what lets the server stay out of the
 * operation taxonomy entirely (ADR 0001's module split; the same posture as the opaque presence node pointer and the
 * opaque stored metamodel bytes).
 *
 * <p>Precisely: the server validates <b>syntax</b> and never <b>semantics</b>. Round-tripping through {@code Json}
 * does mean a payload that is not well-formed JSON is rejected here rather than fanned out to every peer in the
 * project, which is worth having — one bad frame fails at one connection instead of at N. What the server cannot tell
 * is whether the payload is a sensible operation, and it does not try; a receiver's {@code WireCodec} is the thing
 * that decides that, and it decides it over a closed switch.
 *
 * <p>An unknown or malformed frame is rejected with {@link IllegalArgumentException}. The origin username is never
 * parsed from an incoming frame — the server stamps it from the authenticated session, so an edit cannot be
 * attributed to another user.
 */
public final class SpeculationWire {

    private SpeculationWire() {
    }

    /** A parsed client→server frame. */
    public sealed interface ClientFrame permits Speculate, Abandon {}

    /** "Here are the next operations of my uncommitted edit", with the stream number and the uninterpreted payload. */
    public record Speculate(long seq, Object ops) implements ClientFrame {}

    /** "I abandoned the edit." */
    public record Abandon() implements ClientFrame {}

    /** Parse an inbound client frame, or throw if it is not a well-formed one. */
    public static ClientFrame parseClient(String json) {
        Map<String, Object> m = Json.parseObject(json);
        Object type = m.get("t");
        if (!(type instanceof String t)) {
            throw new IllegalArgumentException("speculation frame missing string 't'");
        }
        switch (t) {
            case "speculate":
                return new Speculate(seq(m), ops(m));
            case "abandon":
                return new Abandon();
            default:
                throw new IllegalArgumentException("unexpected client speculation frame: " + t);
        }
    }

    /** Format a {@code speculated} frame: {@code origin}'s payload, relayed under the number it was sent with. */
    public static String speculated(String origin, long seq, Object ops) {
        return Json.write(Json.obj("t", "speculated", "origin", origin, "seq", seq, "ops", ops));
    }

    /** Format an {@code abandoned} frame: drop {@code origin}'s preview. */
    public static String abandoned(String origin) {
        return Json.write(Json.obj("t", "abandoned", "origin", origin));
    }

    /**
     * The payload, checked only for being an array.
     *
     * <p>The shape check is here because the alternative is relaying a {@code null} or a bare string as if it were a
     * list of operations, and every receiver then rejects it separately — a refusal is cheaper and clearer at the one
     * place that saw the frame first.
     */
    private static Object ops(Map<String, Object> m) {
        Object raw = m.get("ops");
        if (!(raw instanceof java.util.List<?>)) {
            throw new IllegalArgumentException("speculation frame 'ops' must be an array");
        }
        return raw;
    }

    /** The stream number: integral, and a fractional value is refused rather than truncated into a plausible one. */
    private static long seq(Map<String, Object> m) {
        Object v = m.get("seq");
        if (v instanceof Long l) {
            return l;
        }
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (d != Math.floor(d) || Double.isInfinite(d)) {
                throw new IllegalArgumentException("speculation frame 'seq' must be an integer: " + v);
            }
            return (long) d;
        }
        throw new IllegalArgumentException("speculation frame 'seq' must be a number");
    }
}
