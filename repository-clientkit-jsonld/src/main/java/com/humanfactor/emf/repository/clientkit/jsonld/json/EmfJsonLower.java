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
 * Lowers a {@link JsonLdDocument} back to an <a href="https://emfjson.github.io">emfjson</a>-shaped document — the
 * reverse of {@link EmfJson} ({@code docs/design/emfjson-binding-seam.md}), so a project checked out through
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping}'s {@code toModel} becomes emfjson again.
 *
 * <p>Unlike {@link JsonApiLower}, which flattens containment into a side-loaded {@code included} array, emfjson keeps the
 * <b>containment tree nested</b>: an {@link Embedded} child lowers inline as a nested object, and a {@link Ref} lowers to
 * a {@code {"$ref": "id"}} cross-reference — the shape {@link EmfJson} reads. Each node emits its {@code @id} (unless it
 * carries only a skolem-blank id it never had in the source) and its decoupled {@code type}; a {@link Literal} property
 * lowers to a scalar (single, unordered) or a JSON array (ordered or many-valued), mirroring {@link JsonApiLower}.
 *
 * <p>Round-trips with {@link EmfJson}: {@code lower(lift(json)) ≡ json} for an id-mode emfjson containment tree.
 */
public final class EmfJsonLower {

    private EmfJsonLower() {
    }

    /** Lowers {@code document} to an emfjson tree — a single object for one root, else an array of roots. */
    public static Object toJson(JsonLdDocument document) {
        List<Node> roots = document.roots();
        if (roots.size() == 1) {
            return object(roots.get(0));
        }
        List<Object> array = new ArrayList<>(roots.size());
        for (Node root : roots) {
            array.add(object(root));
        }
        return array;
    }

    /** Lowers {@code document} to compact emfjson text. */
    public static String toText(JsonLdDocument document) {
        return Json.write(toJson(document));
    }

    private static Map<String, Object> object(Node node) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!node.id().startsWith("_:")) {
            out.put("@id", node.id()); // a skolem-blank id was never in the source — omit it
        }
        if (node.type() != null) {
            out.put("type", node.type());
        }
        for (Property property : node.properties()) {
            out.put(property.predicate(), lower(property));
        }
        return out;
    }

    /** A property value: a scalar for a single unordered value, else a JSON array; each value by its kind. */
    private static Object lower(Property property) {
        List<Value> values = property.values();
        if (!property.ordered() && values.size() == 1) {
            return value(values.get(0));
        }
        List<Object> array = new ArrayList<>(values.size());
        for (Value value : values) {
            array.add(value(value));
        }
        return array;
    }

    private static Object value(Value value) {
        if (value instanceof Literal literal) {
            return literal.value();               // a datatype scalar
        }
        if (value instanceof Ref ref) {
            Map<String, Object> reference = new LinkedHashMap<>();
            reference.put("$ref", ref.id());      // a cross-reference
            return reference;
        }
        return object(((Embedded) value).node()); // a contained child, nested inline
    }
}
