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
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lifts an id-mode JSON / emfjson document into a {@link JsonLdDocument} using a {@link Rubric} to resolve feature
 * <em>kinds</em> declaratively — the schema-driven counterpart of {@link com.humanfactor.emf.repository.clientkit.jsonld.json.EmfJson}
 * ({@code docs/design/rubric-metamodel-grammar.md}, {@code docs/design/emfjson-binding-seam.md}). Where {@code EmfJson}
 * infers a field's kind from its value, this reads it from the object's class in the Rubric, tracking the current class
 * as it descends through containment. That closes the two gaps pure value-inspection cannot:
 *
 * <ul>
 *   <li><b>plain-JSON references.</b> A {@code ref} feature whose instance value is a bare id (a foreign key, as ordinary
 *       business JSON writes it) becomes a {@link Ref} — value-inspection would read the scalar as a datatype attribute.</li>
 *   <li><b>unordered sets.</b> A many feature declared {@code ordered: false} lifts to an unordered property even though
 *       the JSON is an array — so merge treats reordering as a no-op. Value-inspection always marks a JSON array ordered.</li>
 *   <li><b>schema-typed children.</b> A contained child that carries no {@code type} is typed from the containing
 *       reference's declared target, so plain nested JSON still lands as typed elements.</li>
 * </ul>
 *
 * <p>It <b>degrades gracefully</b>: an object whose class is unknown, or a field the class does not declare, falls back
 * to the same value-inspection {@code EmfJson} uses — first-class when the Rubric covers it, sensible otherwise. A
 * declared <b>feature map</b> is <em>omitted</em> from the document — the {@code JsonLdDocument} pipeline has no
 * feature-map representation, so value-inspecting one here would fabricate a misleading property. Feature maps lift
 * through the neutral {@code Project}'s {@code FeatureMapEntry} path instead: use {@link RubricProjectLift}, which lifts
 * everything else through this class and then overlays the feature-map entries directly onto the project elements.
 */
public final class RubricLift {

    private final Rubric rubric;
    private int blankCounter;

    private RubricLift(Rubric rubric) {
        this.rubric = rubric;
    }

    /** Parses {@code jsonText} and lifts it under {@code rubric}. */
    public static JsonLdDocument toDocument(String jsonText, Rubric rubric) {
        return toDocument(Json.parse(jsonText), rubric);
    }

    /** Lifts an already-parsed JSON tree under {@code rubric}. */
    public static JsonLdDocument toDocument(Object parsed, Rubric rubric) {
        RubricLift lift = new RubricLift(rubric);
        List<Node> roots = new ArrayList<>();
        for (Object root : asRoots(parsed)) {
            roots.add(lift.node(asObject(root), null));
        }
        return new JsonLdDocument(rubric.id(), roots);
    }

    /** @param expectedType the class this object is declared to be (from a containment target), or {@code null} for a root. */
    private Node node(Map<String, Object> object, String expectedType) {
        String id = null;
        String declaredType = null;
        for (Map.Entry<String, Object> e : object.entrySet()) {
            switch (e.getKey()) {
                case "@id" -> id = string(e.getValue());
                case "type", "@type" -> declaredType = string(e.getValue());
                case "eClass" -> { if (declaredType == null) declaredType = decouple(string(e.getValue())); }
                default -> { }
            }
        }
        String type = declaredType != null ? declaredType : expectedType; // schema-typed when the instance omits it
        String className = localName(type);                                // the class to resolve features against
        List<Property> properties = new ArrayList<>();
        for (Map.Entry<String, Object> e : object.entrySet()) {
            String name = e.getKey();
            if (name.equals("@id") || name.equals("type") || name.equals("@type") || name.equals("eClass")) {
                continue;
            }
            Property property = property(className, name, e.getValue());
            if (property != null) { // a declared feature map is omitted here — RubricProjectLift carries it
                properties.add(property);
            }
        }
        if (id == null) {
            id = "_:rub" + (blankCounter++);
        }
        return new Node(id, type, properties);
    }

    /** Whether a declared feature is {@code transient} — computed, not persisted, so not versionable structure. */
    static boolean isTransient(Feature feature) {
        return feature instanceof Attribute a ? a.isTransient()
                : feature instanceof Reference r && r.isTransient();
    }

    /** @return the property, or {@code null} for a declared feature map (which the {@code JsonLdDocument} cannot carry). */
    private Property property(String className, String name, Object value) {
        Optional<Feature> feature = className == null ? Optional.empty() : rubric.feature(className, name);
        if (feature.isPresent()) {
            if (isTransient(feature.get())) {
                // A transient feature is not part of the persisted state, so it never enters the versioned graph.
                // This mirrors what the EMF binding already does (EmfModelMapper.toModelElement skips transient
                // attributes and references): without it, one metamodel expressed two ways would project into two
                // different Projects, and the Rubric path would version data the EMF path drops.
                return null;
            }
            if (feature.get() instanceof Attribute attribute) {
                return attribute(name, value, attribute);
            }
            if (feature.get() instanceof Reference reference) {
                return reference(name, value, reference);
            }
            return null; // a feature map is not representable here — RubricProjectLift overlays it onto the Project
        }
        return inspected(name, value); // undeclared type/feature: degrade to value-inspection
    }

    private static Property attribute(String name, Object value, Attribute attribute) {
        List<Value> values = new ArrayList<>();
        List<Object> seen = attribute.unique() ? new ArrayList<>() : null;
        for (Object scalar : asList(value)) {
            // A unique attribute (declared unique, mirroring EMF's EAttribute.isUnique) is a set — a repeated value is
            // dropped at lift, the datatype analogue of the reference dedup below. A bag (the default) keeps duplicates.
            if (seen != null) {
                if (seen.contains(scalar)) {
                    continue;
                }
                seen.add(scalar);
            }
            values.add(new Literal(scalar));
        }
        return new Property(name, orderedList(value, attribute.ordered()), values);
    }

    private Property reference(String name, Object value, Reference reference) {
        List<Value> values = new ArrayList<>();
        List<String> seenRefs = new ArrayList<>();
        for (Object item : asList(value)) {
            if (reference.containment() && item instanceof Map<?, ?>) {
                values.add(new Embedded(node(asObject(item), reference.type()))); // child typed by the target class
            } else {
                // References are unique (every EMF EReference is isUnique()), so a repeated target is dropped —
                // matching the neutral model's reference semantics and EMF's EList. Without this, a malformed instance
                // with a duplicate id would lift to a duplicate-bearing reference that later trips a write-through EMF
                // model. Containment children are distinct objects, so only plain cross-references dedupe.
                String id = refId(item); // a nested {"$ref":id} OR a bare foreign-key id (plain JSON)
                if (seenRefs.contains(id)) {
                    continue;
                }
                seenRefs.add(id);
                values.add(new Ref(id));
            }
        }
        return new Property(name, orderedList(value, reference.ordered()), values);
    }

    /** The value-inspection fallback — identical to {@code EmfJson}: scalar → attribute, {@code $ref} → reference, object → containment. */
    private Property inspected(String name, Object value) {
        List<Value> values = new ArrayList<>();
        for (Object item : asList(value)) {
            if (isRef(item)) {
                values.add(new Ref(refId(item)));
            } else if (item instanceof Map<?, ?>) {
                values.add(new Embedded(node(asObject(item), null)));
            } else {
                values.add(new Literal(item));
            }
        }
        return new Property(name, value instanceof List, values); // inspection can only trust the JSON's own ordering
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    /** A JSON array lifts to an ordered property only when the feature is itself ordered; a scalar is single (unordered). */
    private static boolean orderedList(Object value, boolean featureOrdered) {
        return value instanceof List && featureOrdered;
    }

    private static String refId(Object item) {
        return isRef(item) ? string(asObject(item).get("$ref")) : string(item);
    }

    private static boolean isRef(Object item) {
        return item instanceof Map<?, ?> map && map.containsKey("$ref");
    }

    /** The local class name of a possibly-qualified {@code alias:Type} — the part after the colon. */
    private static String localName(String type) {
        if (type == null) {
            return null;
        }
        int colon = type.indexOf(':');
        return colon >= 0 ? type.substring(colon + 1) : type;
    }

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
            throw new IllegalArgumentException("rubric lift: expected an object, got " + value);
        }
        return (Map<String, Object>) map;
    }
}
