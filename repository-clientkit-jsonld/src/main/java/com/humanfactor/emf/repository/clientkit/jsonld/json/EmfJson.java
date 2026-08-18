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
import java.util.List;
import java.util.Map;

/**
 * Lifts an <a href="https://emfjson.github.io">emfjson</a>-shaped document — in <b>id mode</b>, EMF-decoupled — into a
 * {@link JsonLdDocument} (the emfjson binding <em>source</em>; {@code docs/design/emfjson-binding-seam.md}). Like
 * {@link JsonApi} it needs no per-field configuration: the emfjson shape already carries all three facts raw JSON omits,
 * so this recognizes the fixed scaffolding rather than being configured field-by-field, and lands in the same pipeline —
 * the {@link JsonLdDocument} projects to a {@code Project} through
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping}.
 *
 * <p><b>The shape it recognizes.</b> Per {@code emfjson-binding-seam.md}, the two Ecore couplings are already severed:
 * identity is an explicit <b>{@code @id}</b> (never a positional resource fragment — the merge-correctness rule), and
 * type is a decoupled <b>{@code type}</b> string (an opaque {@code metamodelId}-scoped type name, optionally an
 * {@code alias:Type} qualified name), with a raw EMF <b>{@code eClass}</b> URI accepted and decoupled to its fragment as
 * an onboarding convenience. Everything else is a feature, classified by inspecting its value:
 * <ul>
 *   <li>a scalar, or an array of scalars → a datatype <b>attribute</b>;</li>
 *   <li>a {@code {"$ref": "id"}} object, or an array of them → a cross-<b>reference</b> (the {@code $ref} unwrapped to
 *       the bare id, which is what {@link JsonLdModelMapping} resolves);</li>
 *   <li>a nested object, or an array of them → <b>containment</b> (recursively lifted).</li>
 * </ul>
 * A JSON array is ordered, so a many-valued feature lifts to an ordered ({@code @list}) property — matching Vellum's
 * default. An object with no {@code @id} is given a blank id, which the mapper skolemizes.
 */
public final class EmfJson {

    private int blankCounter;

    private EmfJson() {
    }

    /** Parses emfjson text and lifts it, under the metamodel id {@code metamodelId}. */
    public static JsonLdDocument toDocument(String jsonText, String metamodelId) {
        return toDocument(Json.parse(jsonText), metamodelId);
    }

    /**
     * Lifts an already-parsed emfjson tree — a single root object, or a top-level array of roots. Each root is a
     * containment tree; cross-references between elements are {@code {"$ref": "id"}} objects.
     */
    public static JsonLdDocument toDocument(Object parsed, String metamodelId) {
        EmfJson emf = new EmfJson();
        List<Node> roots = new ArrayList<>();
        for (Object root : asRoots(parsed)) {
            roots.add(emf.node(asObject(root)));
        }
        return new JsonLdDocument(metamodelId, roots);
    }

    private Node node(Map<String, Object> object) {
        String id = null;
        String type = null;
        List<Property> properties = new ArrayList<>();
        for (Map.Entry<String, Object> entry : object.entrySet()) {
            String name = entry.getKey();
            Object value = entry.getValue();
            switch (name) {
                case "@id" -> id = string(value);
                case "type" -> type = string(value);
                case "eClass" -> { if (type == null) type = decouple(string(value)); } // raw-emfjson onboarding
                default -> properties.add(feature(name, value));
            }
        }
        if (id == null) {
            id = "_:emf" + (blankCounter++); // positional identity — the mapper skolemizes it
        }
        return new Node(id, type, properties);
    }

    /** A feature property, its kind read from the value: scalar(s) → attribute, {@code $ref}(s) → reference, node(s) → containment. */
    private Property feature(String name, Object value) {
        List<Object> items = asList(value);
        boolean ordered = value instanceof List;
        List<Value> values = new ArrayList<>(items.size());
        for (Object item : items) {
            values.add(value(item));
        }
        return new Property(name, ordered, values);
    }

    private Value value(Object item) {
        if (isRef(item)) {
            return new Ref(string(asObject(item).get("$ref")));
        }
        if (item instanceof Map<?, ?>) {
            return new Embedded(node(asObject(item))); // a nested object is a contained child
        }
        return new Literal(item); // a scalar is a datatype value
    }

    // --- shape helpers -------------------------------------------------------------------------------------------

    /** A {@code {"$ref": …}} cross-reference object (as opposed to a contained child node). */
    private static boolean isRef(Object item) {
        return item instanceof Map<?, ?> map && map.containsKey("$ref");
    }

    /** Decouples a raw EMF {@code eClass} URI to its type name — the fragment after {@code //} (or the whole string). */
    private static String decouple(String eClass) {
        if (eClass == null) {
            return null;
        }
        int slash = eClass.lastIndexOf('/');
        return slash >= 0 ? eClass.substring(slash + 1) : eClass;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /** The top-level roots: a single object, or the elements of a top-level array. */
    private static List<Object> asRoots(Object parsed) {
        return parsed instanceof List<?> list ? new ArrayList<>(list) : List.of(parsed);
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
            throw new IllegalArgumentException("emfjson: expected an object, got " + value);
        }
        return (Map<String, Object>) map;
    }
}
