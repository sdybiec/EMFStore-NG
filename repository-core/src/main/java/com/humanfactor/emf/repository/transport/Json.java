package com.humanfactor.emf.repository.transport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A minimal, dependency-free JSON reader/writer for the transport layer (spec §3.2, §14.3).
 *
 * <p>Values are plain Java: {@link Map}&lt;String,Object&gt; for objects, {@link List} for
 * arrays, {@link String}, {@link Long}/{@link Double} for numbers, {@link Boolean}, and
 * {@code null}. Deliberately small — only what {@link WireCodec} emits and consumes — and it
 * never reflects or instantiates arbitrary classes, so untrusted input cannot drive class
 * loading or gadget-chain deserialization (unlike Java serialization or Hessian). This is the
 * safe-by-construction property that motivates JSON as the interoperable default transport.
 */
public final class Json {

    private Json() {
    }

    /** Builds an ordered map from key/value pairs, allowing {@code null} values. */
    public static Map<String, Object> obj(Object... keyValues) {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            m.put((String) keyValues[i], keyValues[i + 1]);
        }
        return m;
    }

    public static String write(Object value) {
        StringBuilder sb = new StringBuilder();
        writeValue(new StringBuilderSink(sb), value, false);
        return sb.toString();
    }

    /**
     * Somewhere for the writer to put characters, so one writer can serve a string and a hash alike.
     *
     * <p>Added because {@code ProjectDigest} was building a JSON string per model element purely to feed it to a
     * digest — measured at 19 % of that digest's allocation, on top of the 47 % spent on a sorted deep copy of
     * the element made only so the string would come out in canonical order. Both exist to get bytes into a
     * hash, and a hash does not need them.
     *
     * <p>It is an interface and not {@link Appendable} on purpose: {@code Appendable} throws {@code IOException}
     * from every method, which would put a checked exception on the writer and on every caller of it for the
     * sake of a sink that cannot fail.
     */
    public interface Sink {

        /** Adds one character. */
        void put(char c);

        /** Adds every character of {@code text}. */
        void put(String text);
    }

    /**
     * Writes {@code value} into {@code sink}, optionally in canonical key order.
     *
     * <p><b>The same writer {@link #write(Object)} uses</b>, which is the point: a second JSON writer for the
     * digest would be a second answer to "what are these bytes?", and two answers to that drifting apart is the
     * defect the drift package exists to detect. There is one escaping rule and one number format here, and both
     * paths go through them.
     *
     * @param canonicalKeyOrder when true, each object's keys are written in sorted order rather than the map's
     *     own. This is the rule {@code CanonicalForm} applies by building a sorted copy; applying it <em>as the
     *     bytes are written</em> is what lets the copy go. The two are pinned against each other by
     *     {@code ProjectDigestTest} rather than trusted to stay equal
     */
    public static void write(Sink sink, Object value, boolean canonicalKeyOrder) {
        writeValue(sink, value, canonicalKeyOrder);
    }

    /** The sink {@link #write(Object)} writes through, so the string path and the streaming path share code. */
    private static final class StringBuilderSink implements Sink {
        private final StringBuilder sb;

        StringBuilderSink(StringBuilder sb) {
            this.sb = sb;
        }

        @Override
        public void put(char c) {
            sb.append(c);
        }

        @Override
        public void put(String text) {
            sb.append(text);
        }
    }

    public static Object parse(String text) {
        Parser p = new Parser(text);
        Object v = p.readValue();
        p.skipWs();
        if (!p.atEnd()) {
            throw new IllegalArgumentException("JSON: trailing content @" + p.pos);
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        Object v = parse(text);
        if (!(v instanceof Map)) {
            throw new IllegalArgumentException("JSON: expected an object");
        }
        return (Map<String, Object>) v;
    }

    // ---- writer ----------------------------------------------------------------

    private static void writeValue(Sink sink, Object v, boolean canonicalKeyOrder) {
        if (v == null) {
            sink.put("null");
        } else if (v instanceof String s) {
            writeString(sink, s);
        } else if (v instanceof Boolean b) {
            sink.put(b.booleanValue() ? "true" : "false");
        } else if (v instanceof Map<?, ?> m) {
            writeObject(sink, m, canonicalKeyOrder);
        } else if (v instanceof List<?> l) {
            writeArray(sink, l, canonicalKeyOrder);
        } else if (v instanceof Number n) {
            writeNumber(sink, n);
        } else {
            throw new IllegalArgumentException("JSON: unsupported value " + v.getClass());
        }
    }

    private static void writeNumber(Sink sink, Number n) {
        if (n instanceof Double || n instanceof Float) {
            double d = n.doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new IllegalArgumentException("JSON: non-finite number");
            }
            // String.valueOf is what StringBuilder.append(double) is specified to append, so moving to a sink
            // cannot change a rendered number. Same for the long below.
            sink.put(String.valueOf(d));
        } else {
            sink.put(String.valueOf(n.longValue()));
        }
    }

    private static void writeObject(Sink sink, Map<?, ?> m, boolean canonicalKeyOrder) {
        sink.put('{');
        if (canonicalKeyOrder) {
            writeSortedEntries(sink, m);
            return;
        }
        boolean first = true;
        for (Map.Entry<?, ?> e : m.entrySet()) {
            if (!first) {
                sink.put(',');
            }
            first = false;
            writeString(sink, String.valueOf(e.getKey()));
            sink.put(':');
            writeValue(sink, e.getValue(), false);
        }
        sink.put('}');
    }

    /**
     * One object's entries in sorted key order, sorting only <em>this</em> object's keys.
     *
     * <p>A {@code String[]} of keys rather than a sorted copy of the map: the array is this node's width and is
     * released as soon as the node is written, where a copy is the whole subtree and lives until the document
     * does. {@link java.util.Arrays#sort} on strings orders by {@code compareTo}, which is the order a
     * {@code TreeMap} keeps, so the bytes are the same ones a sorted copy would have produced.
     *
     * <p><b>A duplicate key is refused rather than resolved.</b> Keys are stringified, so two different keys can
     * collide — and a sorted copy built with {@code put} would keep one of them, this would write both, and the
     * two canonical forms would disagree. No wire map can reach it ({@code Map<String, Object>} cannot hold the
     * same key twice) and the throw is here so that if one ever does, it says so instead of producing a digest
     * that depends on which path computed it.
     */
    private static void writeSortedEntries(Sink sink, Map<?, ?> m) {
        String[] keys = new String[m.size()];
        int n = 0;
        for (Object key : m.keySet()) {
            keys[n++] = String.valueOf(key);
        }
        java.util.Arrays.sort(keys);
        for (int i = 0; i < keys.length; i++) {
            if (i > 0) {
                if (keys[i].equals(keys[i - 1])) {
                    throw new IllegalArgumentException(
                            "JSON: two keys stringify to \"" + keys[i] + "\", so this object has no single "
                                    + "canonical form");
                }
                sink.put(',');
            }
            writeString(sink, keys[i]);
            sink.put(':');
            writeValue(sink, valueOf(m, keys[i]), true);
        }
        sink.put('}');
    }

    /**
     * The value under the entry whose key stringifies to {@code key}.
     *
     * <p>{@code containsKey} first, so a string-keyed map — which every wire map is — costs a hash lookup.
     * The scan behind it is for a map whose keys are something else, where {@code get} would miss; without it
     * this method would be a linear search per key and so quadratic in an object's width, which is a poor
     * trade for a method that exists to make writing cheaper. A null value is a legitimate JSON {@code null},
     * which is why the test is {@code containsKey} and not {@code get(key) != null}.
     */
    private static Object valueOf(Map<?, ?> m, String key) {
        if (m.containsKey(key)) {
            return m.get(key);
        }
        for (Map.Entry<?, ?> e : m.entrySet()) {
            if (key.equals(String.valueOf(e.getKey()))) {
                return e.getValue();
            }
        }
        throw new IllegalStateException("JSON: key vanished between sorting and writing: " + key);
    }

    private static void writeArray(Sink sink, List<?> l, boolean canonicalKeyOrder) {
        sink.put('[');
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) {
                sink.put(',');
            }
            writeValue(sink, l.get(i), canonicalKeyOrder);
        }
        sink.put(']');
    }

    /**
     * Writes {@code s} as a JSON string. Runs of characters that need no escape go to the sink whole, as one
     * {@link Sink#put(String)}, and only the characters that do are written one at a time.
     *
     * <p>Measured, not tidied: putting every character separately was the largest single cost of the browser
     * engine's merge reply, because the transpiled {@code StringBuilder.append(char)} converts each character to a
     * string. The bytes are unchanged, since both sinks define {@code put(String)} as {@code put(char)} over every
     * character; {@code JsonWriteStringTest} holds the two paths equal over every escape and a surrogate pair.
     */
    private static void writeString(Sink sink, String s) {
        sink.put('"');
        int run = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c != '"' && c != '\\') {
                continue;
            }
            if (i > run) {
                sink.put(s.substring(run, i));
            }
            run = i + 1;
            switch (c) {
                case '"' -> sink.put("\\\"");
                case '\\' -> sink.put("\\\\");
                case '\n' -> sink.put("\\n");
                case '\r' -> sink.put("\\r");
                case '\t' -> sink.put("\\t");
                case '\b' -> sink.put("\\b");
                case '\f' -> sink.put("\\f");
                default -> {
                    String hex = Integer.toHexString(c);
                    sink.put("\\u");
                    for (int pad = hex.length(); pad < 4; pad++) {
                        sink.put('0');
                    }
                    sink.put(hex);
                }
            }
        }
        if (run == 0) {
            sink.put(s);
        } else if (run < s.length()) {
            sink.put(s.substring(run));
        }
        sink.put('"');
    }

    // ---- parser ----------------------------------------------------------------

    private static final class Parser {
        private final String s;
        private int pos;

        Parser(String s) {
            this.s = s;
        }

        boolean atEnd() {
            return pos >= s.length();
        }

        void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        Object readValue() {
            skipWs();
            if (atEnd()) {
                throw err("unexpected end");
            }
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't', 'f' -> readBoolean();
                case 'n' -> readNull();
                default -> readNumber();
            };
        }

        Map<String, Object> readObject() {
            pos++; // consume '{'
            Map<String, Object> m = new LinkedHashMap<>();
            skipWs();
            if (!atEnd() && s.charAt(pos) == '}') {
                pos++;
                return m;
            }
            while (true) {
                skipWs();
                String key = readString();
                skipWs();
                expect(':');
                m.put(key, readValue());
                skipWs();
                char c = next();
                if (c == '}') {
                    return m;
                }
                if (c != ',') {
                    throw err("expected ',' or '}'");
                }
            }
        }

        List<Object> readArray() {
            pos++; // consume '['
            List<Object> l = new ArrayList<>();
            skipWs();
            if (!atEnd() && s.charAt(pos) == ']') {
                pos++;
                return l;
            }
            while (true) {
                l.add(readValue());
                skipWs();
                char c = next();
                if (c == ']') {
                    return l;
                }
                if (c != ',') {
                    throw err("expected ',' or ']'");
                }
            }
        }

        /**
         * Reads a JSON string. Runs with no escape are taken as one {@code substring}, and a string with none — almost
         * every string in a model — needs no builder at all. Appending one character at a time was most of the
         * browser engine's parse, because the transpiled {@code StringBuilder.append(char)} converts each character to
         * a string (design ledger, 2026-12-11). {@code JsonParseStringTest} holds the result, and the errors, to what
         * the per-character reader returned.
         */
        String readString() {
            skipWs();
            expect('"');
            int run = pos;
            StringBuilder sb = null;
            while (true) {
                if (atEnd()) {
                    throw err("unterminated string");
                }
                char c = s.charAt(pos);
                if (c == '"') {
                    String tail = s.substring(run, pos);
                    pos++;
                    return sb == null ? tail : sb.append(tail).toString();
                }
                if (c != '\\') {
                    pos++;
                    continue;
                }
                if (sb == null) {
                    sb = new StringBuilder();
                }
                sb.append(s.substring(run, pos));
                pos++;
                char e = s.charAt(pos++);
                switch (e) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        pos += 4;
                    }
                    default -> throw err("bad escape \\" + e);
                }
                run = pos;
            }
        }

        Boolean readBoolean() {
            if (s.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw err("invalid literal");
        }

        Object readNull() {
            if (s.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw err("invalid literal");
        }

        Number readNumber() {
            int start = pos;
            boolean dbl = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == '-' || c == '+' || (c >= '0' && c <= '9')) {
                    pos++;
                } else if (c == '.' || c == 'e' || c == 'E') {
                    dbl = true;
                    pos++;
                } else {
                    break;
                }
            }
            String num = s.substring(start, pos);
            if (num.isEmpty()) {
                throw err("invalid number");
            }
            // Note: do NOT fold these into a ternary — a `cond ? Double : Long` expression
            // triggers binary numeric promotion and silently widens the Long branch to double.
            if (dbl) {
                return Double.valueOf(num);
            }
            return Long.valueOf(num);
        }

        char next() {
            if (atEnd()) {
                throw err("unexpected end");
            }
            return s.charAt(pos++);
        }

        void expect(char c) {
            if (atEnd() || s.charAt(pos) != c) {
                throw err("expected '" + c + "'");
            }
            pos++;
        }

        IllegalArgumentException err(String msg) {
            return new IllegalArgumentException("JSON: " + msg + " @" + pos);
        }
    }
}
