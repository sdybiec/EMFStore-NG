package com.humanfactor.emf.repository.clientkit.jsonld.json;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.clientkit.jsonld.json.JsonBinding.Field;
import com.humanfactor.emf.repository.clientkit.jsonld.json.JsonBinding.Kind;
import com.humanfactor.emf.repository.transport.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lifts a plain-JSON document into a {@link JsonLdDocument} using a {@link JsonBinding} (ADR 0009) — the front door
 * that makes plain JSON first-class. The binding supplies the identity, type, and attribute/​reference/​containment
 * split that JSON omits; the resulting {@code JsonLdDocument} then projects to a {@code Project} through the existing
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping}, so nothing about the neutral round-trip is
 * re-implemented.
 *
 * <p>An object with no {@link Kind#ID id} field is given a fresh blank label — positional identity, which the mapper
 * skolemizes. That identity is stable <em>within</em> the project but, like anonymous JSON generally, cannot be matched
 * across a fresh re-import; a binding that names a real id field avoids this. JSON arrays are ordered, so a
 * many-valued field lifts to an ordered ({@code @list}) property.
 */
public final class JsonLift {

    private final JsonBinding binding;
    private int blankCounter;

    private JsonLift(JsonBinding binding) {
        this.binding = binding;
    }

    /** Parses {@code jsonText} and lifts it under {@code binding}. */
    public static JsonLdDocument fromText(String jsonText, JsonBinding binding) {
        return toDocument(Json.parse(jsonText), binding);
    }

    /** Lifts an already-parsed JSON tree (a {@link Map}, {@link List}, or scalar) under {@code binding}. */
    public static JsonLdDocument toDocument(Object json, JsonBinding binding) {
        JsonLift lift = new JsonLift(binding);
        List<Node> roots = new ArrayList<>();
        for (Object object : asObjects(json)) {
            roots.add(lift.node(asObject(object), JsonPath.root()));
        }
        return new JsonLdDocument(binding.metamodelId(), roots);
    }

    private Node node(Map<String, Object> object, JsonPath at) {
        String id = null;
        String type = binding.typeConstant(at);
        List<Property> properties = new ArrayList<>();
        for (Map.Entry<String, Object> entry : object.entrySet()) {
            String name = entry.getKey();
            Object value = entry.getValue();
            JsonPath fieldPath = at.field(name);
            Field field = binding.field(name, fieldPath);
            switch (field.kind()) {
                case ID -> id = String.valueOf(value);
                case TYPE -> type = value == null ? type : String.valueOf(value);
                case ATTRIBUTE -> properties.add(property(name, value, literals(value)));
                case REFERENCE -> properties.add(property(name, value, references(value)));
                case CONTAINMENT -> properties.add(property(name, value, containment(value, fieldPath)));
            }
        }
        if (id == null) {
            id = "_:auto" + (blankCounter++); // positional identity — the mapper skolemizes it
        }
        return new Node(id, type, properties);
    }

    /** A field's property: ordered ({@code @list}) when the JSON value is an array (JSON arrays are ordered). */
    private static Property property(String name, Object rawValue, List<Value> values) {
        return new Property(name, rawValue instanceof List, values);
    }

    private static List<Value> literals(Object value) {
        List<Value> out = new ArrayList<>();
        for (Object scalar : asList(value)) {
            out.add(new Literal(scalar));
        }
        return out;
    }

    private static List<Value> references(Object value) {
        List<Value> out = new ArrayList<>();
        for (Object id : asList(value)) {
            out.add(new Ref(String.valueOf(id)));
        }
        return out;
    }

    private List<Value> containment(Object value, JsonPath at) {
        List<Value> out = new ArrayList<>();
        int i = 0;
        for (Object child : asList(value)) {
            out.add(new Embedded(node(asObject(child), value instanceof List ? at.index(i++) : at)));
        }
        return out;
    }

    // --- shape helpers -------------------------------------------------------------------------------------------

    /** The top-level objects: a single object, or the elements of a top-level array. */
    private static List<Object> asObjects(Object json) {
        return json instanceof List<?> list ? new ArrayList<>(list) : List.of(json);
    }

    private static List<Object> asList(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        List<Object> single = new ArrayList<>(1);
        single.add(value);
        return single;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("JSON binding: expected an object, got " + value);
        }
        return (Map<String, Object>) map;
    }
}
