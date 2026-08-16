package com.humanfactor.emf.repository.clientkit.jsonld.json;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.transport.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The <b>positional</b> binding source (ADR 0009, {@code docs/design/jsonschema-binding-seam.md}) — the always-answers,
 * low-fidelity fallback at the bottom of the layered chain, for JSON that can be neither annotated
 * ({@link SchemaAnnotationBinding}) nor recognized as a profile ({@link JsonApi}) nor hand-bound
 * ({@link ExplicitBinding}). It privileges no field: every object is given an <em>assigned</em> (blank) identity, all
 * nesting is treated as containment, every scalar as a datatype attribute, and nothing as a cross-reference.
 *
 * <p>Because those decisions are read from the <em>values</em> (a nested object is containment, a scalar is an
 * attribute), and the declarative {@link JsonBinding} seam answers only from a field name and {@link JsonPath} — it
 * never sees the value — this is realized as a dedicated value-inspecting lifter, exactly like {@link JsonApi}, not as a
 * field-role {@code JsonBinding}. It still lands in the same pipeline: the {@link JsonLdDocument} projects to a
 * {@code Project} through {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping}.
 *
 * <p><b>Fidelity.</b> Assigned identity is stable <em>within</em> the imported project (so a single snapshot is
 * internally consistent) but, like anonymous JSON generally, cannot be matched across a fresh re-import — a re-import
 * mints new ids, so a diff against it degrades to heuristic quality rather than the sound id-match Vellum offers bound
 * JSON. This is the deliberate low-fidelity floor: it always produces a model, and never silently pretends to identity
 * it does not have (every node is blank, every node untyped). Give the data a real binding to rise above it.
 */
public final class PositionalBinding {

    private int blankCounter;

    private PositionalBinding() {
    }

    /** Parses JSON text and lifts it positionally, under the metamodel id {@code metamodelId}. */
    public static JsonLdDocument toDocument(String jsonText, String metamodelId) {
        return toDocument(Json.parse(jsonText), metamodelId);
    }

    /** Lifts an already-parsed JSON tree positionally: a single object, or a top-level array of objects. */
    public static JsonLdDocument toDocument(Object parsed, String metamodelId) {
        PositionalBinding positional = new PositionalBinding();
        List<Node> roots = new ArrayList<>();
        for (Object object : topLevel(parsed)) {
            roots.add(positional.node(asObject(object)));
        }
        return new JsonLdDocument(metamodelId, roots);
    }

    private Node node(Map<String, Object> object) {
        String id = "_:pos" + (blankCounter++); // assigned (positional) identity — the mapper skolemizes it
        List<Property> properties = new ArrayList<>();
        for (Map.Entry<String, Object> entry : object.entrySet()) {
            properties.add(property(entry.getKey(), entry.getValue()));
        }
        return new Node(id, null, properties); // untyped: positional infers no type name
    }

    /** A JSON array is an ordered property; a lone value is a single unordered one. Each element is classified by shape. */
    private Property property(String name, Object value) {
        if (value instanceof List<?> list) {
            List<Value> values = new ArrayList<>(list.size());
            for (Object element : list) {
                values.add(value(element));
            }
            return new Property(name, true, values); // JSON arrays are ordered
        }
        return new Property(name, false, List.of(value(value)));
    }

    /** A nested object is containment; anything else is a datatype literal. Positional binding makes no references. */
    private Value value(Object element) {
        if (element instanceof Map<?, ?> nested) {
            return new Embedded(node(asObject(nested))); // all nesting is containment
        }
        return new Literal(element);
    }

    /** The top-level objects: a single object, or the elements of a top-level array. */
    private static List<Object> topLevel(Object json) {
        return json instanceof List<?> list ? new ArrayList<>(list) : List.of(json);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("positional binding: expected an object, got " + value);
        }
        return (Map<String, Object>) map;
    }
}
