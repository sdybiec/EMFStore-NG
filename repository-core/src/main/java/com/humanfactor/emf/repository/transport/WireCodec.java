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
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.api.LockToken;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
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
        List<Object> elements = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            elements.add(encodeElement(project.element(id)));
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
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(rawOut));
        out.writeInt(SNAPSHOT_MAGIC);
        out.writeInt(SNAPSHOT_VERSION);
        out.writeInt(ids.size());
        for (ModelElementId id : ids) {
            writeNeutral(encodeElement(project.element(id)), out); // one element's map at a time — never the whole graph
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
        DataInputStream in = new DataInputStream(new BufferedInputStream(rawIn));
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

    /** Encodes an attribute value with a kind tag so its exact Java type round-trips. */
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
            return Json.obj("k", "l", "v", l);
        }
        if (v instanceof Short sh) {
            return Json.obj("k", "sh", "v", (long) sh);
        }
        if (v instanceof Byte by) {
            return Json.obj("k", "by", "v", (long) by);
        }
        if (v instanceof Double d) {
            return Json.obj("k", "d", "v", d);
        }
        if (v instanceof Float f) {
            return Json.obj("k", "f", "v", (double) f);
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
            return Json.obj("k", "t", "v", t.toString());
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
            case "l" -> num(v).longValue();
            case "sh" -> (short) num(v).longValue();
            case "by" -> (byte) num(v).longValue();
            case "d" -> num(v).doubleValue();
            case "f" -> (float) num(v).doubleValue();
            case "c" -> ((String) v).charAt(0);
            case "bi" -> new BigInteger((String) v);
            case "bd" -> new BigDecimal((String) v);
            case "t" -> Instant.parse((String) v);
            case "ref" -> ModelElementId.fromString((String) v);
            default -> throw new IllegalArgumentException("unknown value kind: " + k);
        };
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
                "timestamp", log.timestamp() == null ? null : log.timestamp().toString(),
                "message", log.message());
    }

    public static LogMessage decodeLog(Object json) {
        Map<String, Object> m = asMap(json);
        String ts = (String) m.get("timestamp");
        return new LogMessage((String) m.get("author"), ts == null ? null : Instant.parse(ts),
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
            return Json.obj("op", "featureMap",
                    "element", fm.modelElementId().value(), "feature", fm.featureName(),
                    "isAdd", fm.isAdd(), "index", (long) fm.index(),
                    "entryFeature", fm.entry().feature(), "entryValue", encodeMapValue(fm.entry().value()));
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
                    new FeatureMapEntry(str(m, "entryFeature"), decodeMapValue(m.get("entryValue"))));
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
