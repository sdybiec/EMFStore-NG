package com.humanfactor.emf.repository.clientkit.jsonld.json;

import com.humanfactor.emf.repository.transport.Json;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A {@link JsonBinding} read from a JSON <b>Schema</b> annotated with a small {@code x-vellum-*} vocabulary (ADR 0009,
 * {@code docs/design/jsonschema-binding-seam.md}) — the house-JSON path: <em>annotate an existing schema, change no
 * data</em>. Where {@link ExplicitBinding} carries the three answers in hand-written code, this sources them from the
 * schema itself, so the schema doubles as binding declaration.
 *
 * <p>The vocabulary, each keyword placed on a property's subschema:
 * <ul>
 *   <li>{@code "x-vellum-id": true} — this property's value is the object's stable identity (its {@code @id}).</li>
 *   <li>{@code "x-vellum-type": true} — this property's value is the object's type name (a discriminator / {@code @type}).</li>
 *   <li>{@code "x-vellum-ref": "TargetType"} — this property holds another object's id (a cross-reference);
 *       the string value is the advisory target type ({@code true} for an untyped ref).</li>
 *   <li>{@code "x-vellum-containment": true} — this property holds a nested object (or array of them) owned by this one.</li>
 * </ul>
 * A property with no keyword is a datatype attribute. Separately, an object schema may carry
 * {@code "x-vellum-type": "Book"} (a <em>string</em>, not on a property) to fix a constant type for objects it
 * describes when no discriminator field is present. The schema's {@code $id} becomes the {@link #metamodelId()} (an
 * override is accepted when the schema declares none).
 *
 * <p>The binding is <b>name-keyed</b>, like {@link ExplicitBinding}: the whole schema tree — nested {@code properties},
 * {@code items}, {@code $defs} — is scanned once and its annotated field names collected, so a field name that plays the
 * same role wherever it appears (the common case) is answered directly. Per-<em>position</em> keying (distinguishing a
 * name that is an id here and an attribute there, resolving {@code $ref}) is the {@link JsonPath}-aware refinement this
 * seam leaves open; the last classification wins if a name is annotated inconsistently across the schema.
 */
public final class SchemaAnnotationBinding implements JsonBinding {

    static final String X_ID = "x-vellum-id";
    static final String X_TYPE = "x-vellum-type";
    static final String X_REF = "x-vellum-ref";
    static final String X_CONTAINMENT = "x-vellum-containment";

    private final String metamodelId;
    private final Map<String, Field> byName;
    private final String idField;
    private final String typeField;
    private final String typeConstant;

    private SchemaAnnotationBinding(String metamodelId, Scan scan) {
        this.metamodelId = metamodelId;
        this.byName = Map.copyOf(scan.byName);
        this.idField = scan.idField;
        this.typeField = scan.typeField;
        this.typeConstant = scan.typeConstant;
    }

    /** Reads an annotated JSON Schema from text; its {@code $id} is the metamodel id. */
    public static SchemaAnnotationBinding fromText(String schemaJson) {
        return of(asObject(Json.parse(schemaJson)), null);
    }

    /** Reads an already-parsed annotated JSON Schema; its {@code $id} is the metamodel id. */
    public static SchemaAnnotationBinding of(Map<String, Object> schema) {
        return of(schema, null);
    }

    /** Reads an annotated JSON Schema, using {@code metamodelIdOverride} when the schema declares no {@code $id}. */
    public static SchemaAnnotationBinding of(Map<String, Object> schema, String metamodelIdOverride) {
        Scan scan = new Scan();
        scan.walk(schema);
        String id = metamodelIdOverride != null ? metamodelIdOverride : string(schema.get("$id"));
        if (id == null) {
            throw new IllegalArgumentException("annotated schema has no $id and no metamodel id override");
        }
        return new SchemaAnnotationBinding(id, scan);
    }

    @Override
    public String metamodelId() {
        return metamodelId;
    }

    @Override
    public Field field(String name, JsonPath at) {
        return byName.getOrDefault(name, Field.of(Kind.ATTRIBUTE)); // an un-annotated field is a datatype attribute
    }

    @Override
    public String typeConstant(JsonPath at) {
        return typeConstant;
    }

    @Override
    public String idField(JsonPath at) {
        return idField;
    }

    @Override
    public String typeField(JsonPath at) {
        return typeField;
    }

    /** One depth-first pass over the schema tree, collecting annotated field names and the constant type. */
    private static final class Scan {
        private final Map<String, Field> byName = new HashMap<>();
        private String idField;
        private String typeField;
        private String typeConstant;

        private void walk(Object schemaNode) {
            if (schemaNode instanceof Map<?, ?> raw) {
                Map<String, Object> schema = cast(raw);
                if (schema.get(X_TYPE) instanceof String constant) {
                    typeConstant = constant; // a schema-level string fixes the type for objects it describes
                }
                if (schema.get("properties") instanceof Map<?, ?> properties) {
                    for (Map.Entry<String, Object> property : cast(properties).entrySet()) {
                        if (property.getValue() instanceof Map<?, ?> subschema) {
                            classify(property.getKey(), cast(subschema));
                        }
                    }
                }
                schema.values().forEach(this::walk); // descend into items / $defs / nested subschemas
            } else if (schemaNode instanceof List<?> list) {
                list.forEach(this::walk); // allOf / anyOf / oneOf and other schema arrays
            }
        }

        /** Maps a property's {@code x-vellum-*} keyword to a field role; an un-keyed property is an attribute. */
        private void classify(String name, Map<String, Object> subschema) {
            if (flag(subschema.get(X_ID))) {
                byName.put(name, Field.of(Kind.ID));
                idField = name;
            } else if (subschema.containsKey(X_REF)) {
                Object target = subschema.get(X_REF);
                byName.put(name, new Field(Kind.REFERENCE, target instanceof String type ? type : null));
            } else if (flag(subschema.get(X_CONTAINMENT))) {
                byName.put(name, Field.of(Kind.CONTAINMENT));
            } else if (flag(subschema.get(X_TYPE))) {
                byName.put(name, Field.of(Kind.TYPE));
                typeField = name;
            }
            // otherwise: a datatype attribute — no entry needed (field() defaults to ATTRIBUTE)
        }
    }

    /** A boolean marker keyword is set when it is {@code true} (JSON boolean or the string {@code "true"}). */
    private static boolean flag(Object value) {
        return Boolean.TRUE.equals(value) || "true".equals(value);
    }

    private static String string(Object value) {
        return value instanceof String s ? s : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("JSON Schema: expected an object, got " + value);
        }
        return (Map<String, Object>) map;
    }
}
