package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.api.LockToken;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Translates the domain wire types to and from JSON-able structures (the plain
 * {@link Map}/{@link List}/scalar model {@link Json} reads and writes). This is the fixed
 * schema of the JSON/HTTPS transport (spec §3.2): the whole operation taxonomy (§4.2), model
 * elements and their typed attribute values, projects, change packages, and log messages.
 *
 * <p>Because decoding is a closed {@code switch} over known type tags — never reflective
 * instantiation — a malicious payload can at worst produce a well-typed but rejected value;
 * it cannot load or construct arbitrary classes.
 */
public final class WireCodec {

    private WireCodec() {
    }

    // ---- Project ---------------------------------------------------------------

    public static Map<String, Object> encodeProject(Project project) {
        return encodeProject(project, com.humanfactor.emf.repository.progress.WorkCounter.NONE);
    }

    /**
     * {@link #encodeProject(Project)}, counting the elements encoded on the way — the publish side of the wait
     * {@code ServerConnection.checkout(String, WorkCounter)} describes on the read side.
     *
     * <h2>Why this side can be counted when the checkout's cannot</h2>
     *
     * The two are mirror images and the mirror inverts which binding can report. A checkout's cost is the
     * server's decode, so the HTTP binding sees one response and has nothing to observe. A share's cost is
     * <em>this loop</em>, which runs in the client that called it — so over HTTP the units are on the near side
     * of the wire and a bar over them is measuring the work rather than the bytes.
     *
     * <h2>It counts and never states a total, deliberately</h2>
     *
     * {@code expecting} is not called, because {@link Project#elementIds()} is an {@code Iterable} with no
     * {@code size()} and the only way to a denominator is a pre-walk of every id — which on the projects this
     * exists for is a quarter of a million iterations whose sole output is a number. The same refusal
     * {@code EmfWorkspaceProject.checkout} records, and {@code ProgressSink.counting} already turns a counter
     * that works without expecting into an honest indeterminate task rather than dropping the units.
     *
     * <p>The caller learns the count anyway, by tallying what it is told: after this returns, the units reported
     * <em>are</em> the element count, which is what lets a second phase have a real total. That is the whole
     * reason this reports per element rather than once at the end.
     */
    public static Map<String, Object> encodeProject(
            Project project, com.humanfactor.emf.repository.progress.WorkCounter counter) {
        List<Object> elements = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            // For reading: this encodes a whole project and never edits one, and a lazy project keeps whatever
            // `element` hands out (ADR 0017 §4.4).
            elements.add(encodeElement(project.elementForReading(id)));
            counter.worked(1);
        }
        return Json.obj("elements", elements);
    }

    public static Project decodeProject(Object json) {
        InMemoryProject project = new InMemoryProject();
        for (Object element : asList(asMap(json).get("elements"))) {
            project.addElement(decodeElement(element));
        }
        return project;
    }

    // ---- Project snapshot stream (bounded-memory durable state) -----------------

    private static final int SNAPSHOT_MAGIC = 0x564C4D53; // 'V''L''M''S' — never 0xAC 0xED, so a Java-serialized snapshot is distinguishable
    private static final int SNAPSHOT_VERSION = 1;

    /**
     * Streams {@code project} as a flat run of elements: a 12-byte header (magic, version, count) then each element's
     * tag-encoded neutral form, one after another. Only a single element's encoding is ever in memory, so — unlike
     * Java serialization — there is no handle table pinning the whole graph and no recursion proportional to the
     * element count; a very large model serializes in roughly its own footprint with bounded stack. The caller owns
     * {@code project} for the duration (durable writers pass a fresh base copy, so nothing mutates it concurrently).
     */
    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — the browser uses the JSON codec, not the binary/stream variants
    public static void writeProjectStream(Project project, OutputStream rawOut) throws IOException {
        List<ModelElementId> ids = new ArrayList<>();
        project.elementIds().forEach(ids::add); // ids only — cheap; gives a stable count and iteration order
        // The checkout's unlocked buffer: under the JDK's, the lock was 47% of writing a 628,146-element project
        // (Sonoteca D-1029). The stream is written by one thread from start to end.
        DataOutputStream out = new DataOutputStream(new UnlockedBufferedOutput(rawOut));
        out.writeInt(SNAPSHOT_MAGIC);
        out.writeInt(SNAPSHOT_VERSION);
        out.writeInt(ids.size());
        for (ModelElementId id : ids) {
            // elementForReading, or the sentence above this method is false. One element's neutral map at a time is
            // true of what this builds, but element() PROMOTES on a lazy project, so the walk would leave the whole
            // project resident in its overlay — bounded in what the stream holds and unbounded in what the source
            // keeps. This writer only ever reads.
            writeNeutral(encodeElement(project.elementForReading(id)), out);
        }
        out.flush();
    }

    /**
     * Reads a project written by {@link #writeProjectStream}, adding one element at a time. Peak memory is the
     * project being built plus a single element's neutral form; the per-element decode recurses only within that
     * element (bounded depth), so neither memory nor stack scales with the element count.
     */
    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — the browser uses the JSON codec, not the binary/stream variants
    public static Project readProjectStream(InputStream rawIn) throws IOException {
        // Unlocked for writeProjectStream's reason; the lock was a fifth of reading the same project (D-1029).
        DataInputStream in = new DataInputStream(new UnlockedBufferedInput(rawIn));
        int magic = in.readInt();
        if (magic != SNAPSHOT_MAGIC) {
            throw new IOException("not a Vellum project snapshot stream (magic 0x" + Integer.toHexString(magic) + ")");
        }
        int version = in.readInt();
        if (version != SNAPSHOT_VERSION) {
            throw new IOException("unsupported project snapshot version " + version);
        }
        int count = in.readInt();
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < count; i++) {
            project.addElement(decodeElement(readNeutral(in)));
        }
        return project;
    }

    // ---- ModelElement ----------------------------------------------------------

    public static Map<String, Object> encodeElement(ModelElement element) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        for (Map.Entry<String, Object> a : element.attributes().entrySet()) {
            attributes.put(a.getKey(), encodeValue(a.getValue()));
        }
        Map<String, Object> references = new LinkedHashMap<>();
        for (Map.Entry<String, List<ModelElementId>> r : element.allReferences().entrySet()) {
            if (!r.getValue().isEmpty()) {
                references.put(r.getKey(), encodeIds(r.getValue()));
            }
        }
        Map<String, Object> maps = new LinkedHashMap<>();
        for (Map.Entry<String, Map<Object, MapValue>> mf : element.allMaps().entrySet()) {
            if (mf.getValue().isEmpty()) {
                continue;
            }
            List<Object> entries = new ArrayList<>();
            for (Map.Entry<Object, MapValue> e : mf.getValue().entrySet()) {
                entries.add(Json.obj("key", encodeValue(e.getKey()), "value", encodeMapValue(e.getValue())));
            }
            maps.put(mf.getKey(), entries);
        }
        Map<String, Object> featureMaps = new LinkedHashMap<>();
        for (Map.Entry<String, List<FeatureMapEntry>> fm : element.allFeatureMaps().entrySet()) {
            if (fm.getValue().isEmpty()) {
                continue;
            }
            List<Object> entries = new ArrayList<>();
            for (FeatureMapEntry e : fm.getValue()) {
                entries.add(Json.obj("feature", e.feature(), "value", encodeMapValue(e.value())));
            }
            featureMaps.put(fm.getKey(), entries);
        }
        Map<String, Object> multiAttributes = new LinkedHashMap<>();
        for (Map.Entry<String, List<Object>> ma : element.allMultiAttributes().entrySet()) {
            if (ma.getValue().isEmpty()) {
                continue;
            }
            List<Object> encoded = new ArrayList<>();
            for (Object value : ma.getValue()) {
                encoded.add(encodeValue(value));
            }
            multiAttributes.put(ma.getKey(), encoded);
        }
        return Json.obj(
                "id", element.id().value(),
                "type", element.type(),
                "attributes", attributes,
                "references", references,
                "maps", maps,
                "featureMaps", featureMaps,
                "multiAttributes", multiAttributes);
    }

    public static ModelElement decodeElement(Object json) {
        Map<String, Object> m = asMap(json);
        ModelElement element = ModelElement.create(ModelElementId.fromString(str(m, "id")), (String) m.get("type"));
        for (Map.Entry<String, Object> a : asMap(m.getOrDefault("attributes", Map.of())).entrySet()) {
            element.setAttribute(a.getKey(), decodeValue(a.getValue()));
        }
        for (Map.Entry<String, Object> r : asMap(m.getOrDefault("references", Map.of())).entrySet()) {
            element.references(r.getKey()).addAll(decodeIds(r.getValue()));
        }
        for (Map.Entry<String, Object> mf : asMap(m.getOrDefault("maps", Map.of())).entrySet()) {
            Map<Object, MapValue> target = element.mapValues(mf.getKey());
            for (Object entry : asList(mf.getValue())) {
                Map<String, Object> e = asMap(entry);
                target.put(decodeValue(e.get("key")), decodeMapValue(e.get("value")));
            }
        }
        for (Map.Entry<String, Object> fm : asMap(m.getOrDefault("featureMaps", Map.of())).entrySet()) {
            List<FeatureMapEntry> target = element.featureMap(fm.getKey());
            for (Object entry : asList(fm.getValue())) {
                Map<String, Object> e = asMap(entry);
                target.add(new FeatureMapEntry(str(e, "feature"), decodeMapValue(e.get("value"))));
            }
        }
        for (Map.Entry<String, Object> ma : asMap(m.getOrDefault("multiAttributes", Map.of())).entrySet()) {
            List<Object> target = element.attributeValues(ma.getKey());
            for (Object value : asList(ma.getValue())) {
                target.add(decodeValue(value));
            }
        }
        return element;
    }

    /** A map-entry value cell as a neutral structure: a reference id, or a tagged datatype value. */
    static Object encodeMapValue(MapValue v) {
        if (v == null) {
            return null;
        }
        return v.isReference()
                ? Json.obj("ref", v.reference().value())
                : Json.obj("dat", encodeValue(v.datatype()));
    }

    static MapValue decodeMapValue(Object json) {
        if (json == null) {
            return null;
        }
        Map<String, Object> m = asMap(json);
        return m.containsKey("ref")
                ? MapValue.ref(ModelElementId.fromString((String) m.get("ref")))
                : MapValue.datatype(decodeValue(m.get("dat")));
    }

    // ---- typed attribute value -------------------------------------------------

    /**
     * Encodes an attribute value with a kind tag so its exact Java type round-trips.
     *
     * <h2>Why {@code l}, {@code d} and {@code f} carry their value as a string</h2>
     *
     * <p>A JSON number is a decimal literal, and two things read this wire form that cannot hold one faithfully:
     *
     * <ol>
     *   <li><b>Every JavaScript consumer.</b> A JSON number becomes an IEEE-754 double, so any integer past
     *       2<sup>53</sup> is silently rounded — {@code Long.MAX_VALUE} round-trips through {@code JSON.parse} as
     *       {@code 9223372036854776000}. The browser client does exactly this round-trip on its own pending log
     *       ({@code workspace-host.ts}: parse the session's operations, stringify them into the store, read them
     *       back), so this was not theoretical: a {@code long} attribute above 2<sup>53</sup> was corrupted by the
     *       client's own crash-recovery path.</li>
     *   <li><b>The transpiled engine's own formatter.</b> {@code Json.writeNumber} renders a double with
     *       {@code Double.toString}, which J2CL emulates by deferring to JavaScript's number-to-string algorithm.
     *       They disagree: {@code 1.0} against {@code 1}, {@code 1.0E21} against {@code 1e+21}, {@code 4.9E-324}
     *       against {@code 5e-324}. Identical models therefore serialised to different text in the two runtimes —
     *       harmless while nothing compared the text, and fatal for a state digest defined over it, which would
     *       report two agreeing replicas as drift. Measured; see {@code docs/design/the-browser-digest.md} §3.</li>
     * </ol>
     *
     * <p>So a double is carried as the decimal string of {@link Double#doubleToLongBits}, and a long as its own
     * decimal string. Both are produced and consumed by integer operations that J2CL emulates exactly, which is
     * the whole point: <b>the representation had to stop depending on either runtime's floating-point
     * formatter.</b> A float widens to double first, exactly as it did before, so only the rendering changed.
     *
     * <p>This is the third representation in this method to reach for a string for this reason — {@code bi} and
     * {@code bd} were already strings because a JSON number cannot carry a {@code BigInteger} or preserve a
     * {@code BigDecimal}'s scale. The rule those three share is worth stating: <b>a JSON number is safe only for
     * values that fit in a double exactly, which means 32-bit integers and nothing else.</b> {@code i},
     * {@code sh} and {@code by} qualify; {@code l}, {@code d} and {@code f} never did.
     *
     * <p><b>Reading old data.</b> {@code decodeValue} accepts either form for these three kinds, so every blob
     * written before this change still decodes. Only the writer moved; there is no migration to run and no
     * format flag, because the two forms are distinguishable by JSON type rather than by version.
     */
    static Object encodeValue(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof String s) {
            return Json.obj("k", "s", "v", s);
        }
        if (v instanceof Boolean b) {
            return Json.obj("k", "b", "v", b);
        }
        if (v instanceof Integer i) {
            return Json.obj("k", "i", "v", (long) i);
        }
        if (v instanceof Long l) {
            return Json.obj("k", "l", "v", Long.toString(l)); // a JSON number cannot hold it — see the javadoc
        }
        if (v instanceof Short sh) {
            return Json.obj("k", "sh", "v", (long) sh);
        }
        if (v instanceof Byte by) {
            return Json.obj("k", "by", "v", (long) by);
        }
        if (v instanceof Double d) {
            return Json.obj("k", "d", "v", Long.toString(Double.doubleToLongBits(d)));
        }
        if (v instanceof Float f) {
            return Json.obj("k", "f", "v", Long.toString(Double.doubleToLongBits((double) f)));
        }
        if (v instanceof Character c) {
            return Json.obj("k", "c", "v", String.valueOf(c));
        }
        if (v instanceof BigInteger bi) {
            return Json.obj("k", "bi", "v", bi.toString());
        }
        if (v instanceof BigDecimal bd) {
            return Json.obj("k", "bd", "v", bd.toString());
        }
        if (v instanceof Instant t) {
            return Json.obj("k", "t", "v", instantToWire(t));
        }
        if (v instanceof ModelElementId ref) {
            return Json.obj("k", "ref", "v", ref.value()); // an EObject map key, carried as its element id
        }
        // Unknown value type: carry its string form (enums, custom datatypes).
        return Json.obj("k", "s", "v", v.toString());
    }

    static Object decodeValue(Object json) {
        if (json == null) {
            return null;
        }
        Map<String, Object> m = asMap(json);
        String k = str(m, "k");
        Object v = m.get("v");
        return switch (k) {
            case "s" -> (String) v;
            case "b" -> (Boolean) v;
            case "i" -> (int) num(v).longValue();
            case "l" -> exactLong(v);
            case "sh" -> (short) num(v).longValue();
            case "by" -> (byte) num(v).longValue();
            case "d" -> exactDouble(v);
            case "f" -> (float) exactDouble(v);
            case "c" -> ((String) v).charAt(0);
            case "bi" -> new BigInteger((String) v);
            case "bd" -> new BigDecimal((String) v);
            case "t" -> instantFromWire((String) v);
            case "ref" -> ModelElementId.fromString((String) v);
            default -> throw new IllegalArgumentException("unknown value kind: " + k);
        };
    }

    /**
     * A {@code long} from either the current string form or the legacy JSON-number form.
     *
     * <p>The legacy branch cannot be made exact — a number that arrived through any JavaScript parser above
     * 2<sup>53</sup> was already rounded before it got here, and nothing at this end can recover it. It is kept
     * because blobs written before the change must still read, and it is deliberately <em>not</em> written any
     * more, so the exposure shrinks as data is rewritten rather than persisting.
     */
    private static long exactLong(Object v) {
        return v instanceof String s ? Long.parseLong(s) : num(v).longValue();
    }

    /**
     * A {@code double} from either the current bit-pattern string or the legacy JSON-number form.
     *
     * <p>{@link Double#longBitsToDouble} is the exact inverse of {@link Double#doubleToLongBits}, including for
     * negative zero and for infinities, which the legacy form could not carry at all — {@code Json.writeNumber}
     * refuses a non-finite double, so a model holding one could not be serialised. It can now.
     */
    private static double exactDouble(Object v) {
        return v instanceof String s ? Double.longBitsToDouble(Long.parseLong(s)) : num(v).doubleValue();
    }

    /**
     * An {@link Instant} as {@code <epochSecond>:<nano>} — two integers, and no calendar.
     *
     * <p>This kind used to travel as {@code Instant.toString()}, which is ISO-8601, which means a calendar and a
     * formatter with its own rules: the fraction is printed in groups of three digits chosen by the smallest
     * group that is exact, omitted entirely when zero, and years outside four digits take a sign. **The browser
     * does not have any of that.** {@code java.time} is not emulated by the J2CL JRE, so the merge core
     * substitutes a hand-written {@code web/emu/Instant} whose {@code parse} accepts only its own
     * {@code epoch:s:n} form and <b>throws on ISO</b> — which meant a project containing a date attribute could
     * not be decoded in the browser at all. Measured, not inferred: the gate threw the first time a {@code t}
     * fixture reached it.
     *
     * <p>So the same rule that moved doubles to bit patterns applies here, and for the same reason: <b>the wire
     * form must not depend on a formatter the two runtimes do not share.</b> Seconds and nanos are integers,
     * both sides already have {@code ofEpochSecond} / {@code getEpochSecond} / {@code getNano}, and no calendar
     * is involved in either direction.
     *
     * <p>The legacy ISO form is still accepted on read, distinguished by the {@code T} that every ISO instant
     * carries and this form never does. That branch keeps old blobs readable on the JVM; in the browser it
     * throws exactly as it always has, which is no regression and is the reason the fix is in the writer.
     */
    private static String instantToWire(Instant t) {
        return t.getEpochSecond() + ":" + t.getNano();
    }

    private static Instant instantFromWire(String s) {
        if (s.indexOf('T') >= 0) {
            return Instant.parse(s); // a blob written before the wire form changed
        }
        int sep = s.indexOf(':');
        return Instant.ofEpochSecond(Long.parseLong(s.substring(0, sep)), Long.parseLong(s.substring(sep + 1)));
    }

    // ---- ChangePackage / LogMessage --------------------------------------------

    public static Map<String, Object> encodeChangePackage(ChangePackage cp) {
        return Json.obj(
                "operations", encodeOps(cp.operations()),
                "logMessage", encodeLog(cp.logMessage()));
    }

    public static ChangePackage decodeChangePackage(Object json) {
        Map<String, Object> m = asMap(json);
        return new ChangePackage(decodeOps(m.get("operations")), decodeLog(m.get("logMessage")));
    }

    public static Map<String, Object> encodeLog(LogMessage log) {
        return Json.obj(
                "author", log.author(),
                // Same representation as the `t` value kind, and for the same reason — a change package crossing
                // to the browser would otherwise carry an ISO timestamp its Instant cannot parse. Latent rather
                // than live today, because a browser-authored package leaves this null (measured), but it is the
                // same defect one layer up and there is no reason to leave the two encodings different.
                "timestamp", log.timestamp() == null ? null : instantToWire(log.timestamp()),
                "message", log.message());
    }

    public static LogMessage decodeLog(Object json) {
        Map<String, Object> m = asMap(json);
        String ts = (String) m.get("timestamp");
        return new LogMessage((String) m.get("author"), ts == null ? null : instantFromWire(ts),
                (String) m.get("message"));
    }

    // ---- sync lock token (spec §7.3) -------------------------------------------

    public static Map<String, Object> encodeLock(LockToken token) {
        return Json.obj(
                "projectId", token.projectId(),
                "owner", token.owner(),
                "expiresAt", token.expiresAt(),
                "id", token.id());
    }

    public static LockToken decodeLock(Object json) {
        Map<String, Object> m = asMap(json);
        return new LockToken(str(m, "projectId"), str(m, "owner"),
                num(m.get("expiresAt")).longValue(), num(m.get("id")).longValue());
    }

    // ---- operation taxonomy (spec §4.2) ----------------------------------------

    public static List<Object> encodeOps(List<AbstractOperation> ops) {
        List<Object> out = new ArrayList<>(ops.size());
        for (AbstractOperation op : ops) {
            out.add(encodeOp(op));
        }
        return out;
    }

    public static List<AbstractOperation> decodeOps(Object json) {
        List<AbstractOperation> out = new ArrayList<>();
        for (Object op : asList(json)) {
            out.add(decodeOp(op));
        }
        return out;
    }

    public static Map<String, Object> encodeOp(AbstractOperation op) {
        // MReferenceMoveOperation must precede MultiReferenceOperation (it is a subtype).
        if (op instanceof AttributeOperation a) {
            return Json.obj("op", "attribute",
                    "element", a.modelElementId().value(), "feature", a.featureName(),
                    "oldValue", encodeValue(a.oldValue()), "newValue", encodeValue(a.newValue()));
        }
        if (op instanceof ReparentOperation rp) {
            return Json.obj("op", "reparent",
                    "child", rp.child().value(),
                    "oldParent", rp.oldParent().value(), "oldFeature", rp.oldFeature(),
                    "oldIndex", (long) rp.oldIndex(),
                    "newParent", rp.newParent().value(), "newFeature", rp.newFeature(),
                    "newIndex", (long) rp.newIndex());
        }
        if (op instanceof MReferenceMoveOperation mv) {
            return Json.obj("op", "moveRef",
                    "element", mv.modelElementId().value(), "feature", mv.featureName(),
                    "value", mv.value().value(),
                    "oldIndex", (long) mv.oldIndex(), "newIndex", (long) mv.newIndex());
        }
        if (op instanceof MultiReferenceOperation mr) {
            return Json.obj("op", "multiRef",
                    "element", mr.modelElementId().value(), "feature", mr.featureName(),
                    "bidirectional", mr.bidirectional(), "opposite", mr.oppositeFeature(),
                    "isAdd", mr.isAdd(), "index", (long) mr.index(), "values", encodeIds(mr.values()),
                    "unique", mr.unique());
        }
        if (op instanceof SingleReferenceOperation sr) {
            return Json.obj("op", "singleRef",
                    "element", sr.modelElementId().value(), "feature", sr.featureName(),
                    "bidirectional", sr.bidirectional(), "opposite", sr.oppositeFeature(),
                    "oldValue", sr.oldValue() == null ? null : sr.oldValue().value(),
                    "newValue", sr.newValue() == null ? null : sr.newValue().value());
        }
        if (op instanceof CreateDeleteOperation cd) {
            List<Object> elements = new ArrayList<>();
            for (ModelElement e : cd.elements()) {
                elements.add(encodeElement(e));
            }
            return Json.obj("op", "createDelete", "isDelete", cd.isDelete(), "elements", elements);
        }
        if (op instanceof CompositeOperation c) {
            return Json.obj("op", "composite",
                    "representative", c.modelElementId() == null ? null : c.modelElementId().value(),
                    "label", c.label(),
                    "subOperations", encodeOps(c.subOperations()));
        }
        if (op instanceof MapOperation mp) {
            return Json.obj("op", "map",
                    "element", mp.modelElementId().value(), "feature", mp.featureName(),
                    "key", encodeValue(mp.key()),
                    "oldValue", encodeMapValue(mp.oldValue()), "newValue", encodeMapValue(mp.newValue()));
        }
        // FeatureMapMoveOperation must precede FeatureMapOperation (it is a subtype).
        if (op instanceof FeatureMapMoveOperation fm) {
            return Json.obj("op", "moveFeatureMap",
                    "element", fm.modelElementId().value(), "feature", fm.featureName(),
                    "entryFeature", fm.entry().feature(), "entryValue", encodeMapValue(fm.entry().value()),
                    "oldIndex", (long) fm.oldIndex(), "newIndex", (long) fm.newIndex());
        }
        if (op instanceof FeatureMapOperation fm) {
            Map<String, Object> encoded = Json.obj("op", "featureMap",
                    "element", fm.modelElementId().value(), "feature", fm.featureName(),
                    "isAdd", fm.isAdd(), "index", (long) fm.index(),
                    "entryFeature", fm.entry().feature(), "entryValue", encodeMapValue(fm.entry().value()));
            if (fm.unique()) {
                // Written only when true: absent decodes as a bag, which is what every record before the flag meant,
                // so the bytes of every operation that does not set it are exactly what they were.
                encoded.put("unique", true);
            }
            return encoded;
        }
        // MAttributeMoveOperation must precede MultiAttributeOperation (it is a subtype).
        if (op instanceof MAttributeMoveOperation mv) {
            return Json.obj("op", "moveAttr",
                    "element", mv.modelElementId().value(), "feature", mv.featureName(),
                    "value", encodeValue(mv.value()),
                    "oldIndex", (long) mv.oldIndex(), "newIndex", (long) mv.newIndex());
        }
        if (op instanceof MultiAttributeOperation ma) {
            List<Object> encoded = new ArrayList<>();
            for (Object value : ma.values()) {
                encoded.add(encodeValue(value));
            }
            return Json.obj("op", "multiAttr",
                    "element", ma.modelElementId().value(), "feature", ma.featureName(),
                    "isAdd", ma.isAdd(), "index", (long) ma.index(), "values", encoded,
                    "unique", ma.unique());
        }
        throw new IllegalArgumentException("cannot encode operation type " + op.getClass());
    }

    public static AbstractOperation decodeOp(Object json) {
        Map<String, Object> m = asMap(json);
        String op = str(m, "op");
        return switch (op) {
            case "attribute" -> new AttributeOperation(
                    id(m, "element"), str(m, "feature"), decodeValue(m.get("oldValue")), decodeValue(m.get("newValue")));
            case "reparent" -> new ReparentOperation(
                    id(m, "child"), id(m, "oldParent"), str(m, "oldFeature"), intt(m, "oldIndex"),
                    id(m, "newParent"), str(m, "newFeature"), intt(m, "newIndex"));
            case "moveRef" -> new MReferenceMoveOperation(
                    id(m, "element"), str(m, "feature"), id(m, "value"), intt(m, "oldIndex"), intt(m, "newIndex"));
            case "multiRef" -> new MultiReferenceOperation(
                    id(m, "element"), str(m, "feature"), bool(m, "bidirectional"), (String) m.get("opposite"),
                    bool(m, "isAdd"), intt(m, "index"), decodeIds(m.get("values")),
                    m.containsKey("unique") ? bool(m, "unique") : true); // absent (pre-uniqueness records) => unique
            case "singleRef" -> new SingleReferenceOperation(
                    id(m, "element"), str(m, "feature"), bool(m, "bidirectional"), (String) m.get("opposite"),
                    optId(m.get("oldValue")), optId(m.get("newValue")));
            case "createDelete" -> new CreateDeleteOperation(decodeElements(m.get("elements")), bool(m, "isDelete"));
            case "composite" -> new CompositeOperation(decodeOps(m.get("subOperations")),
                    optId(m.get("representative")), str(m, "label"));
            case "map" -> new MapOperation(id(m, "element"), str(m, "feature"), decodeValue(m.get("key")),
                    decodeMapValue(m.get("oldValue")), decodeMapValue(m.get("newValue")));
            case "moveFeatureMap" -> new FeatureMapMoveOperation(id(m, "element"), str(m, "feature"),
                    new FeatureMapEntry(str(m, "entryFeature"), decodeMapValue(m.get("entryValue"))),
                    intt(m, "oldIndex"), intt(m, "newIndex"));
            case "featureMap" -> new FeatureMapOperation(id(m, "element"), str(m, "feature"),
                    bool(m, "isAdd"), intt(m, "index"),
                    new FeatureMapEntry(str(m, "entryFeature"), decodeMapValue(m.get("entryValue"))),
                    m.containsKey("unique") && bool(m, "unique")); // absent => a bag, as before the flag
            case "moveAttr" -> new MAttributeMoveOperation(id(m, "element"), str(m, "feature"),
                    decodeValue(m.get("value")), intt(m, "oldIndex"), intt(m, "newIndex"));
            case "multiAttr" -> new MultiAttributeOperation(id(m, "element"), str(m, "feature"),
                    bool(m, "isAdd"), intt(m, "index"), decodeValues(m.get("values")),
                    bool(m, "unique")); // absent (pre-uniqueness records, or a bag) => false, the attribute default
            default -> throw new IllegalArgumentException("unknown operation tag: " + op);
        };
    }

    // ---- compact binary form of one operation (spec §14.2) ---------------------
    //
    // A single operation as tagged binary, built on the same op<->neutral mapping as the JSON transport
    // (encodeOp/decodeOp) — so there is no second copy of the taxonomy — but written without JSON's
    // repeated punctuation or Java serialization's per-record class descriptors. Used by the client's
    // DurablePendingLog to keep each offline record small and cheap to write/replay. After encodeOp the
    // neutral graph is a closed set — Map / List / String / Long / Double / Boolean / null — so the codec
    // is a tiny recursive writer over exactly those.

    private static final byte B_NULL = 0;
    private static final byte B_STRING = 1;
    private static final byte B_LONG = 2;
    private static final byte B_DOUBLE = 3;
    private static final byte B_FALSE = 4;
    private static final byte B_TRUE = 5;
    private static final byte B_MAP = 6;
    private static final byte B_LIST = 7;

    /**
     * Writes a checkout as tagged binary: the version and branch, then each element in the {@link #encodeElement}
     * structure, ending with a zero byte. The same structure as the JSON wire, without its text: nothing is
     * formatted or parsed. It is not smaller: keys are still strings, each with a length, and at 628,146 elements
     * it was 348 MB against the JSON's 292. What it saves is time, about a fifth of the client's read (6.1-6.5 s
     * against 7.6-8.2), and more on the server, whose response took 8.0-9.1 s against 12.9-15.4 with its faster
     * gzip level included (Sonoteca D-1025).
     */
    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — the browser uses the JSON codec
    public static void writeCheckoutBinary(String version, String branch, Project project, OutputStream raw)
            throws IOException {
        DataOutputStream out = new DataOutputStream(new UnlockedBufferedOutput(raw));
        out.writeInt(CHECKOUT_MAGIC);
        writeNeutral(version, out);
        writeNeutral(branch, out);
        for (ModelElementId id : project.elementIds()) {
            out.writeByte(1);
            writeNeutral(encodeElement(project.elementForReading(id)), out);
        }
        out.writeByte(0);
        out.flush();
    }

    /** A checkout read back from {@link #writeCheckoutBinary}: the version, the branch and the project. */
    public record BinaryCheckout(String version, String branch, InMemoryProject project) {
    }

    /** Reads {@link #writeCheckoutBinary}'s form, an element at a time. */
    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — the browser uses the JSON codec
    public static BinaryCheckout readCheckoutBinary(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(new UnlockedBufferedInput(raw));
        if (in.readInt() != CHECKOUT_MAGIC) {
            throw new IOException("not a binary checkout");
        }
        String version = (String) readNeutral(in);
        String branch = (String) readNeutral(in);
        InMemoryProject project = new InMemoryProject();
        for (int marker = in.readByte(); marker != 0; marker = in.readByte()) {
            project.addElement(decodeElement(readNeutral(in)));
        }
        return new BinaryCheckout(version, branch, project);
    }

    /**
     * A read buffer without a lock, for the one thread that reads a checkout.
     *
     * <p>Since Java 19 {@link java.io.BufferedInputStream} takes a lock on every call, and the neutral codec makes a
     * call for each tag, length and string: on a 628,146-element checkout the locking was most of the read. Read
     * through this, under the same {@link DataInputStream}, the checkout took 2.9-3.7 s against 4.7-5.3, and the
     * server's write gained alike through {@link UnlockedBufferedOutput} (Sonoteca D-1026). A checkout's stream is
     * read by one thread from start to end, so there is nothing for the lock to protect.
     */
    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — the browser uses the JSON codec
    static final class UnlockedBufferedInput extends InputStream {
        private final InputStream in;
        private final byte[] buf = new byte[1 << 16];
        private int pos;
        private int lim;

        UnlockedBufferedInput(InputStream in) {
            this.in = in;
        }

        private boolean fill() throws IOException {
            int n = in.read(buf, 0, buf.length);
            if (n <= 0) {
                return false;
            }
            pos = 0;
            lim = n;
            return true;
        }

        @Override
        public int read() throws IOException {
            if (pos == lim && !fill()) {
                return -1;
            }
            return buf[pos++] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (pos == lim) {
                if (len >= buf.length) {
                    return in.read(b, off, len); // a long string goes straight into its own array
                }
                if (!fill()) {
                    return -1;
                }
            }
            int n = Math.min(len, lim - pos);
            System.arraycopy(buf, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    /** The write side of {@link UnlockedBufferedInput}, for the one thread that writes a checkout. */
    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — the browser uses the JSON codec
    static final class UnlockedBufferedOutput extends OutputStream {
        private final OutputStream out;
        private final byte[] buf = new byte[1 << 16];
        private int pos;

        UnlockedBufferedOutput(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            if (pos == buf.length) {
                drain();
            }
            buf[pos++] = (byte) b;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (len > buf.length - pos) {
                drain();
                if (len >= buf.length) {
                    out.write(b, off, len);
                    return;
                }
            }
            System.arraycopy(b, off, buf, pos, len);
            pos += len;
        }

        private void drain() throws IOException {
            if (pos > 0) {
                out.write(buf, 0, pos);
                pos = 0;
            }
        }

        @Override
        public void flush() throws IOException {
            drain();
            out.flush();
        }

        @Override
        public void close() throws IOException {
            flush();
            out.close();
        }
    }

    /** "VCK1", so a body that is not one is refused rather than misread. */
    private static final int CHECKOUT_MAGIC = 0x56434B31;

    /** Encodes one operation to compact tagged binary. */
    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — the browser uses the JSON codec, not the binary/stream variants
    public static byte[] encodeOpBinary(AbstractOperation op) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(128);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            writeNeutral(encodeOp(op), out);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot encode operation", e);
        }
        return bytes.toByteArray();
    }

    /** Decodes one operation from the {@link #encodeOpBinary} form. */
    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — the browser uses the JSON codec, not the binary/stream variants
    public static AbstractOperation decodeOpBinary(byte[] bytes) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            return decodeOp(readNeutral(in));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot decode operation", e);
        }
    }

    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — binary codec helper, browser uses the JSON codec
    private static void writeNeutral(Object v, DataOutputStream out) throws IOException {
        if (v == null) {
            out.writeByte(B_NULL);
        } else if (v instanceof String s) {
            out.writeByte(B_STRING);
            writeString(s, out);
        } else if (v instanceof Boolean b) {
            out.writeByte(b ? B_TRUE : B_FALSE);
        } else if (v instanceof Double || v instanceof Float) {
            out.writeByte(B_DOUBLE);
            out.writeDouble(((Number) v).doubleValue());
        } else if (v instanceof Number n) {
            out.writeByte(B_LONG);
            out.writeLong(n.longValue());
        } else if (v instanceof Map<?, ?> m) {
            out.writeByte(B_MAP);
            out.writeInt(m.size());
            for (Map.Entry<?, ?> e : m.entrySet()) {
                writeString((String) e.getKey(), out);
                writeNeutral(e.getValue(), out);
            }
        } else if (v instanceof List<?> list) {
            out.writeByte(B_LIST);
            out.writeInt(list.size());
            for (Object item : list) {
                writeNeutral(item, out);
            }
        } else {
            throw new IllegalArgumentException("cannot binary-encode neutral value " + v.getClass());
        }
    }

    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — binary codec helper, browser uses the JSON codec
    private static Object readNeutral(DataInputStream in) throws IOException {
        byte tag = in.readByte();
        switch (tag) {
            case B_NULL:
                return null;
            case B_STRING:
                return readString(in);
            case B_FALSE:
                return Boolean.FALSE;
            case B_TRUE:
                return Boolean.TRUE;
            case B_LONG:
                return in.readLong();
            case B_DOUBLE:
                return in.readDouble();
            case B_MAP: {
                int n = in.readInt();
                Map<String, Object> m = new LinkedHashMap<>(Math.max(4, n * 2));
                for (int i = 0; i < n; i++) {
                    String key = readString(in);
                    m.put(key, readNeutral(in));
                }
                return m;
            }
            case B_LIST: {
                int n = in.readInt();
                List<Object> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    list.add(readNeutral(in));
                }
                return list;
            }
            default:
                throw new IOException("bad neutral tag " + tag);
        }
    }

    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — binary codec helper, browser uses the JSON codec
    private static void writeString(String s, DataOutputStream out) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }

    @com.humanfactor.emf.repository.GwtIncompatible // java.io streams — binary codec helper, browser uses the JSON codec
    private static String readString(DataInputStream in) throws IOException {
        byte[] b = new byte[in.readInt()];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    // ---- helpers ---------------------------------------------------------------

    private static List<Object> encodeIds(List<ModelElementId> ids) {
        List<Object> out = new ArrayList<>(ids.size());
        for (ModelElementId id : ids) {
            out.add(id.value());
        }
        return out;
    }

    private static List<ModelElementId> decodeIds(Object json) {
        List<ModelElementId> out = new ArrayList<>();
        for (Object id : asList(json)) {
            out.add(ModelElementId.fromString((String) id));
        }
        return out;
    }

    private static List<Object> decodeValues(Object json) {
        List<Object> out = new ArrayList<>();
        for (Object value : asList(json)) {
            out.add(decodeValue(value));
        }
        return out;
    }

    private static List<ModelElement> decodeElements(Object json) {
        List<ModelElement> out = new ArrayList<>();
        for (Object e : asList(json)) {
            out.add(decodeElement(e));
        }
        return out;
    }

    private static ModelElementId id(Map<String, Object> m, String key) {
        return ModelElementId.fromString(str(m, key));
    }

    private static ModelElementId optId(Object value) {
        return value == null ? null : ModelElementId.fromString((String) value);
    }

    private static String str(Map<String, Object> m, String key) {
        return (String) m.get(key);
    }

    private static boolean bool(Map<String, Object> m, String key) {
        return Boolean.TRUE.equals(m.get(key));
    }

    private static int intt(Map<String, Object> m, String key) {
        return num(m.get(key)).intValue();
    }

    private static Number num(Object v) {
        if (!(v instanceof Number n)) {
            throw new IllegalArgumentException("expected number, got " + v);
        }
        return n;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        if (!(o instanceof Map)) {
            throw new IllegalArgumentException("expected JSON object, got " + o);
        }
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o) {
        if (o == null) {
            return List.of();
        }
        if (!(o instanceof List)) {
            throw new IllegalArgumentException("expected JSON array, got " + o);
        }
        return (List<Object>) o;
    }
}
