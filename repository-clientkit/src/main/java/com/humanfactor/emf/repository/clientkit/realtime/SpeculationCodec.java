package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import java.util.List;
import java.util.Map;

/**
 * Encodes and decodes {@link SpeculationFrame}s to and from the JSON text sent over the speculation WebSocket
 * (offline-client spec §10.6). The frame envelope is hand-rolled over the transport-layer {@link Json}, exactly as
 * {@link PresenceCodec} does it; the operations inside are encoded by {@link WireCodec}, the <b>same fixed schema the
 * JSON/HTTPS transport uses for committed changes</b>.
 *
 * <p>Reusing {@code WireCodec} rather than inventing a speculative encoding is the point: an uncommitted operation and
 * a committed one are the same operation, and a second encoding of the operation taxonomy would be a second thing to
 * keep in step with {@code AbstractOperation}. It also inherits the property that matters most for a payload arriving
 * from another user — decoding is a closed {@code switch} over known type tags, never reflective instantiation, so a
 * malicious frame can at worst produce a well-typed value that is then rejected. It cannot load or construct arbitrary
 * classes.
 *
 * <p>A frame with an unknown or missing {@code "t"}, a non-integral {@code seq}, or a malformed operation is rejected
 * with {@link IllegalArgumentException} rather than silently mis-decoded.
 *
 * <p>Wire shapes:
 * <pre>
 *   {"t":"speculate","seq":3,"ops":[ ... ]}
 *   {"t":"abandon"}
 *   {"t":"speculated","origin":"ana","seq":3,"ops":[ ... ]}
 *   {"t":"abandoned","origin":"ana"}
 * </pre>
 */
public final class SpeculationCodec {

    private SpeculationCodec() {
    }

    /** Serializes a frame to its JSON wire form. */
    public static String encode(SpeculationFrame frame) {
        if (frame instanceof SpeculationFrame.Speculate speculate) {
            return Json.write(Json.obj(
                    "t", "speculate",
                    "seq", speculate.seq(),
                    "ops", WireCodec.encodeOps(speculate.ops())));
        }
        if (frame instanceof SpeculationFrame.Abandon) {
            return Json.write(Json.obj("t", "abandon"));
        }
        if (frame instanceof SpeculationFrame.Speculated speculated) {
            return Json.write(Json.obj(
                    "t", "speculated",
                    "origin", speculated.origin(),
                    "seq", speculated.seq(),
                    "ops", WireCodec.encodeOps(speculated.ops())));
        }
        if (frame instanceof SpeculationFrame.Abandoned abandoned) {
            return Json.write(Json.obj("t", "abandoned", "origin", abandoned.origin()));
        }
        throw new IllegalArgumentException("unencodable speculation frame: " + frame);
    }

    /** Parses a JSON wire frame, or throws {@link IllegalArgumentException} if it is not a well-formed frame. */
    public static SpeculationFrame decode(String json) {
        Map<String, Object> m = Json.parseObject(json);
        Object type = m.get("t");
        if (!(type instanceof String t)) {
            throw new IllegalArgumentException("speculation frame missing string 't'");
        }
        switch (t) {
            case "speculate":
                return new SpeculationFrame.Speculate(seq(m), ops(m));
            case "abandon":
                return new SpeculationFrame.Abandon();
            case "speculated":
                return new SpeculationFrame.Speculated(str(m, "origin"), seq(m), ops(m));
            case "abandoned":
                return new SpeculationFrame.Abandoned(str(m, "origin"));
            default:
                throw new IllegalArgumentException("unknown speculation frame type: " + t);
        }
    }

    private static List<AbstractOperation> ops(Map<String, Object> m) {
        Object raw = m.get("ops");
        if (!(raw instanceof List<?>)) {
            throw new IllegalArgumentException("speculation frame 'ops' must be an array");
        }
        return WireCodec.decodeOps(raw);
    }

    /**
     * The stream number. {@code Json} parses an integral literal to a {@link Long}, but a frame from another
     * implementation may spell it as a double, so both are accepted and a fractional value is refused — reading
     * {@code 2.5} as {@code 2} would turn a malformed frame into a plausible out-of-order one.
     */
    private static long seq(Map<String, Object> m) {
        Object v = m.get("seq");
        if (v instanceof Long l) {
            return l;
        }
        if (v instanceof Integer i) {
            return i;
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

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("speculation frame field '" + key + "' must be a string");
        }
        return s;
    }
}
