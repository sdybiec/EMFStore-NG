package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.FeatureMap;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Member;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lowers a neutral {@link Project} back to Rubric-shaped JSON <b>with feature maps</b> — the reverse of
 * {@link RubricProjectLift} ({@code docs/design/rubric-metamodel-grammar.md} §"Feature maps"). {@link RubricLower} over
 * {@link JsonLdModelMapping#toModel} lowers everything a {@link JsonLdDocument} can carry; a {@code featureMap} feature
 * lives only on the {@link ModelElement} (as an ordered {@link FeatureMapEntry} list), so this class lowers the
 * representable structure that way and then <b>injects</b> each feature map's instance array back into its owner object.
 *
 * <p><b>Instance encoding.</b> A feature-map feature lowers to an <em>ordered array of single-key objects</em>, one per
 * entry, in list order (a member may repeat — that is mixed content). An {@code attr}-member entry writes its scalar; a
 * cross-{@code ref}-member entry writes the bare foreign-key id; a <b>containment</b> {@code ref} or a <b>wildcard</b>
 * member entry writes the contained child <em>inline</em> as a nested object — the child lives off the document
 * containment spine (reachable only through the map), so it is lowered through {@link JsonLdModelMapping#nodeOf} and then
 * re-injected in turn, so a feature map nested inside a contained child round-trips too. A named member implies the
 * child's type, so it is omitted (as {@link RubricLower} omits a containment target's type); an open-content wildcard
 * child keeps its own {@code type}.
 *
 * <p>Paired with {@link RubricProjectLift} this makes the plain-JSON round-trip exact for a document a Rubric covers:
 * {@code lower(lift(json)) ≡ json}, feature maps included.
 */
public final class RubricProjectLower {

    private final Rubric rubric;
    private final Project project;
    private final JsonLdModelMapping mapping;

    private RubricProjectLower(Rubric rubric, Project project, JsonLdModelMapping mapping) {
        this.rubric = rubric;
        this.project = project;
        this.mapping = mapping;
    }

    /** Lowers {@code project} under {@code rubric} — a single object for one root, else an array — feature maps included. */
    public static Object toJson(Project project, Rubric rubric) {
        JsonLdModelMapping mapping = new JsonLdModelMapping(rubric.id());
        Object json = RubricLower.toJson(mapping.toModel(project), rubric); // everything the document can carry
        RubricProjectLower lower = new RubricProjectLower(rubric, project, mapping);
        for (Object root : asList(json)) {
            lower.inject(asObject(root), null); // second pass: feature-map arrays back onto the owner objects
        }
        return json;
    }

    /** Lowers {@code project} to compact JSON text. */
    public static String toText(Project project, Rubric rubric) {
        return Json.write(toJson(project, rubric));
    }

    /**
     * Injects the feature-map arrays of one object and descends into containment so a feature map on a deeper contained
     * child is reached too.
     *
     * @param expectedType the class this object is declared to be (from a containment target), or {@code null} for a root
     */
    private void inject(Map<String, Object> object, String expectedType) {
        String className = localName(declaredType(object) != null ? declaredType(object) : expectedType);
        if (className == null) {
            return;
        }
        String id = string(object.get("@id"));
        ModelElement element = id == null ? null : project.element(ModelElementId.fromString(id));
        for (Feature feature : rubric.effectiveFeatures(className)) {
            if (feature instanceof FeatureMap map && element != null) {
                List<FeatureMapEntry> entries = element.featureMap(map.name());
                if (!entries.isEmpty()) { // an empty feature map is absent, symmetric with the lift skipping it
                    object.put(map.name(), array(className, map, entries));
                }
            }
        }
        for (Map.Entry<String, Object> e : object.entrySet()) {
            Optional<Feature> feature = rubric.feature(className, e.getKey());
            if (feature.isPresent() && feature.get() instanceof Reference reference && reference.containment()) {
                for (Object child : asList(e.getValue())) {
                    if (child instanceof Map<?, ?>) {
                        inject(asObject(child), reference.type()); // reach a feature map on a contained child
                    }
                }
            }
        }
    }

    /** The ordered array of single-key entry objects for one feature map. */
    private List<Object> array(String className, FeatureMap map, List<FeatureMapEntry> entries) {
        List<Object> array = new ArrayList<>(entries.size());
        for (FeatureMapEntry entry : entries) {
            Map<String, Object> single = new LinkedHashMap<>(1);
            single.put(entry.feature(), value(map, entry));
            array.add(single);
        }
        return array;
    }

    /** One entry's value: a scalar for a datatype entry, an inline child for a contained member, else a bare ref id. */
    private Object value(FeatureMap map, FeatureMapEntry entry) {
        if (!entry.isReference()) {
            return entry.value().datatype();
        }
        ModelElementId childId = entry.value().reference();
        Member member = map.members().get(entry.feature());
        if (contains(member, childId)) {
            Map<String, Object> child = lowerChild(childId);
            if (member instanceof Member.Ref ref && localName(ref.type()).equals(localName(declaredType(child)))) {
                child.remove("type"); // a named member implies the child's type — omit it, as RubricLower does downward
            }
            return child; // a wildcard child keeps its own type (open content)
        }
        return childId.value(); // cross-reference member → bare foreign-key id
    }

    /** Whether a member's entry contains its child inline: a containment ref or a wildcard, or an undeclared ref whose element exists. */
    private boolean contains(Member member, ModelElementId childId) {
        if (member instanceof Member.Ref ref) {
            return ref.containment();
        }
        if (member instanceof Member.Wildcard) {
            return true; // open content is containment
        }
        return member == null && project.element(childId) != null; // undeclared member: inline it if the element is present
    }

    /** Lowers one contained child element (off the containment spine) to a nested object, its own feature maps injected. */
    private Map<String, Object> lowerChild(ModelElementId childId) {
        Node node = mapping.nodeOf(project, childId);
        Object lowered = RubricLower.toJson(new JsonLdDocument(rubric.id(), List.of(node)), rubric);
        Map<String, Object> child = asObject(lowered);
        inject(child, null); // the child is rendered standalone (its type kept), so resolve its own maps by that type
        return child;
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    private static String declaredType(Map<String, Object> object) {
        return object.get("type") != null ? string(object.get("type"))
                : object.get("@type") != null ? string(object.get("@type")) : null;
    }

    private static String localName(String type) {
        if (type == null) {
            return null;
        }
        int colon = type.indexOf(':');
        return colon >= 0 ? type.substring(colon + 1) : type;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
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
            throw new IllegalArgumentException("rubric project lower: expected an object, got " + value);
        }
        return (Map<String, Object>) map;
    }
}
