package com.humanfactor.emf.repository.clientkit.jsonld.json;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.transport.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lowers a {@link JsonLdDocument} back to a plain-JSON tree using a {@link JsonBinding} (ADR 0009) — the reverse of
 * {@link JsonLift}, so a project checked out through {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping}'s
 * {@code toModel} becomes plain JSON again. Identity and type are written back into the binding's
 * {@link JsonBinding#idField id} / {@link JsonBinding#typeField type} fields; a property's value kind decides its JSON
 * shape (a {@link Literal} → a scalar, a {@link Ref} → its id string, an {@link Embedded} → a nested object), and an
 * ordered ({@code @list}) or many-valued property becomes a JSON array.
 *
 * <p>Round-trips with {@link JsonLift}: {@code lower(toModel(toProject(lift(json)))) ≡ json} for a bound document.
 * Lowering is plain JSON, so a literal's {@code @type}/{@code @language} tag (which the binding path never creates)
 * would be dropped — plain JSON has no place for it.
 */
public final class JsonLower {

    private final JsonBinding binding;

    private JsonLower(JsonBinding binding) {
        this.binding = binding;
    }

    /** Lowers {@code document} to a plain-JSON tree: a single object when it has one root, else an array of objects. */
    public static Object toJson(JsonLdDocument document, JsonBinding binding) {
        JsonLower lower = new JsonLower(binding);
        List<Node> roots = document.roots();
        if (roots.size() == 1) {
            return lower.object(roots.get(0), JsonPath.root());
        }
        List<Object> array = new ArrayList<>(roots.size());
        for (Node root : roots) {
            array.add(lower.object(root, JsonPath.root()));
        }
        return array;
    }

    /** Lowers {@code document} to compact JSON text. */
    public static String toText(JsonLdDocument document, JsonBinding binding) {
        return Json.write(toJson(document, binding));
    }

    private Map<String, Object> object(Node node, JsonPath at) {
        Map<String, Object> json = new LinkedHashMap<>();
        String idField = binding.idField(at);
        if (idField != null) {
            json.put(idField, node.id());
        }
        String typeField = binding.typeField(at);
        if (typeField != null && node.type() != null) {
            json.put(typeField, node.type());
        }
        for (Property property : node.properties()) {
            json.put(property.predicate(), lowerProperty(property, at.field(property.predicate())));
        }
        return json;
    }

    /** A JSON array for an ordered or many-valued property, otherwise the single value. */
    private Object lowerProperty(Property property, JsonPath at) {
        List<Value> values = property.values();
        boolean asArray = property.ordered() || values.size() > 1;
        if (!asArray) {
            return lowerValue(values.get(0), at);
        }
        List<Object> array = new ArrayList<>(values.size());
        int i = 0;
        for (Value value : values) {
            array.add(lowerValue(value, at.index(i++)));
        }
        return array;
    }

    private Object lowerValue(Value value, JsonPath at) {
        if (value instanceof Literal literal) {
            return literal.value();          // plain JSON is untyped — a @type/@language tag is dropped
        }
        if (value instanceof Ref ref) {
            return ref.id();                 // a reference lowers to the target's id
        }
        return object(((Embedded) value).node(), at); // an embedded child lowers to a nested object
    }
}
