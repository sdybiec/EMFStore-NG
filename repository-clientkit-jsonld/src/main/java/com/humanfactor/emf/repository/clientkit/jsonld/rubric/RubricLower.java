package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Attribute;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.transport.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lowers a {@link JsonLdDocument} back to schema-shaped JSON using a {@link Rubric} — the reverse of {@link RubricLift}
 * ({@code docs/design/rubric-metamodel-grammar.md}). Where {@link com.humanfactor.emf.repository.clientkit.jsonld.json.EmfJsonLower}
 * emits the emfjson shape uniformly, this consults the Rubric to write the plain-JSON shape a Rubric-lifted document
 * came from, closing the same three gaps on the way out:
 *
 * <ul>
 *   <li>a cross-{@code ref} feature lowers to a <b>bare foreign-key id</b> (as ordinary business JSON writes it), not a
 *       {@code {"$ref": …}} object;</li>
 *   <li>a <b>many</b> feature lowers to a JSON array even when it currently holds one value, so cardinality matches the
 *       schema;</li>
 *   <li>a contained child's {@code type} is <b>omitted</b> when it equals the containing reference's declared target —
 *       the schema implies it — so plain nested JSON round-trips without gaining a redundant discriminator.</li>
 * </ul>
 *
 * <p>Undeclared fields fall back to value-inspection (a scalar/array by the property's own ordering, a {@code $ref} for
 * a reference), so {@code lower(lift(json)) ≡ json} for an id-mode JSON document the Rubric covers.
 */
public final class RubricLower {

    private final Rubric rubric;

    private RubricLower(Rubric rubric) {
        this.rubric = rubric;
    }

    /** Lowers {@code document} under {@code rubric} — a single object for one root, else an array. */
    public static Object toJson(JsonLdDocument document, Rubric rubric) {
        RubricLower lower = new RubricLower(rubric);
        List<Node> roots = document.roots();
        if (roots.size() == 1) {
            return lower.object(roots.get(0), null);
        }
        List<Object> array = new ArrayList<>(roots.size());
        for (Node root : roots) {
            array.add(lower.object(root, null));
        }
        return array;
    }

    /** Lowers {@code document} to compact JSON text. */
    public static String toText(JsonLdDocument document, Rubric rubric) {
        return Json.write(toJson(document, rubric));
    }

    /** @param expectedType the class this node is declared to be (a containment target); its type is omitted when equal. */
    private Map<String, Object> object(Node node, String expectedType) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!node.id().startsWith("_:")) {
            out.put("@id", node.id());
        }
        String type = node.type();
        if (type != null && !localName(type).equals(expectedType)) {
            out.put("type", type); // kept unless the schema (the containment target) already implies it
        }
        String className = type != null ? localName(type) : expectedType;
        for (Property property : node.properties()) {
            out.put(property.predicate(), lower(className, property));
        }
        return out;
    }

    private Object lower(String className, Property property) {
        Optional<Feature> feature = className == null ? Optional.empty()
                : rubric.feature(className, property.predicate());
        if (feature.isPresent()) {
            if (feature.get() instanceof Attribute attribute) {
                return scalars(property.values(), attribute.many());
            }
            if (feature.get() instanceof Reference reference) {
                return references(property.values(), reference);
            }
            // feature map: not represented in JsonLdDocument — fall through to value-inspection
        }
        return inspected(property); // undeclared feature: value-inspection, like EmfJsonLower
    }

    /** Datatype values: a scalar for a single-valued feature, else a JSON array (a many feature is always an array). */
    private static Object scalars(List<Value> values, boolean many) {
        if (!many && values.size() == 1) {
            return ((Literal) values.get(0)).value();
        }
        List<Object> array = new ArrayList<>(values.size());
        for (Value value : values) {
            array.add(((Literal) value).value());
        }
        return array;
    }

    /** Reference values: containment → nested objects (type omitted when implied); cross → bare foreign-key ids. */
    private Object references(List<Value> values, Reference reference) {
        List<Object> array = new ArrayList<>(values.size());
        for (Value value : values) {
            array.add(reference.containment()
                    ? object(((Embedded) value).node(), reference.type())
                    : idOf(value));
        }
        return reference.many() || array.size() != 1 ? array : array.get(0);
    }

    private static Object idOf(Value value) {
        return value instanceof Ref ref ? ref.id() : ((Embedded) value).node().id();
    }

    /** The value-inspection fallback — mirrors EmfJsonLower: Ref → {"$ref":id}, Embedded → nested, Literal → scalar/array. */
    private Object inspected(Property property) {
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

    private Object value(Value value) {
        if (value instanceof Literal literal) {
            return literal.value();
        }
        if (value instanceof Ref ref) {
            Map<String, Object> reference = new LinkedHashMap<>();
            reference.put("$ref", ref.id());
            return reference;
        }
        return object(((Embedded) value).node(), null);
    }

    private static String localName(String type) {
        int colon = type.indexOf(':');
        return colon >= 0 ? type.substring(colon + 1) : type;
    }
}
