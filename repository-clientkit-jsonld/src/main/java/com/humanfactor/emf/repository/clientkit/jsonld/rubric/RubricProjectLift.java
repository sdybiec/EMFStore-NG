package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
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
 * Lifts a Rubric-typed JSON document to a neutral {@link Project} <b>with feature maps</b>
 * ({@code docs/design/rubric-metamodel-grammar.md} §"Feature maps"). {@link RubricLift} and the
 * {@link JsonLdModelMapping} pipeline carry everything a {@link JsonLdDocument} can represent — identity, attributes,
 * references, containment, ordering — but the document model has <b>no feature-map representation</b>, so a
 * {@code featureMap} feature (EMF's ordered mixed content) cannot travel that way. The core {@code Project} <em>can</em>
 * carry it: {@link ModelElement#featureMap(String)} holds an ordered {@link FeatureMapEntry} list. This class closes the
 * gap by lifting through the document pipeline for the representable structure and then <b>overlaying</b> the feature-map
 * entries directly onto the project elements.
 *
 * <p><b>The two passes.</b>
 * <ol>
 *   <li>{@link RubricLift#toDocument} → {@link JsonLdModelMapping#toProject} builds the base project. A declared feature
 *       map is <em>omitted</em> from the document by {@code RubricLift}, so the owner element arrives with its ordinary
 *       features set and its feature-map feature empty — nothing to undo.</li>
 *   <li>A schema-guided walk of the same JSON revisits every object, and for each {@code featureMap} feature the object's
 *       class declares, appends one {@link FeatureMapEntry} per array element to the owner's {@code featureMap(name)}:
 *       an {@code attr} member becomes a {@linkplain FeatureMapEntry#datatype datatype} entry, a {@code ref} member a
 *       {@linkplain FeatureMapEntry#ref reference} entry, and a <b>containment</b> {@code ref} or a <b>wildcard</b> member
 *       both contains its element — the contained child is lifted (through the same pipeline) and grafted into the
 *       project, the entry referencing it by id, exactly as the core's EMF feature-map mapping stores containment.</li>
 * </ol>
 *
 * <p><b>Ordered, never keyed.</b> A feature map is inherently ordered mixed content, so the entry list preserves array
 * order and a member feature may repeat — the shape the index-addressed {@code FeatureMapOperation}/
 * {@code FeatureMapMoveOperation} edit. There is no per-map conflict knob (see the grammar note).
 *
 * <p><b>Id-mode.</b> Like the rest of the Rubric/emfjson binding this is an <em>id-mode</em> lift: a feature-map owner is
 * located in the base project by its {@code @id}, so an owner (and any ancestor on the path to it) carries an {@code @id}.
 * A contained feature-map child may supply its own {@code @id}; when it omits one a deterministic blank id is minted so
 * the grafted element and its referencing entry agree.
 */
public final class RubricProjectLift {

    private final Rubric rubric;
    private final JsonLdModelMapping mapping;
    private final Project project;
    private int blankCounter;

    private RubricProjectLift(Rubric rubric, Project project) {
        this.rubric = rubric;
        this.mapping = new JsonLdModelMapping(rubric.id());
        this.project = project;
    }

    /** Parses {@code jsonText} and lifts it to a {@link Project} under {@code rubric}, feature maps included. */
    public static Project toProject(String jsonText, Rubric rubric) {
        return toProject(Json.parse(jsonText), rubric);
    }

    /** Lifts an already-parsed JSON tree to a {@link Project} under {@code rubric}, feature maps included. */
    public static Project toProject(Object parsed, Rubric rubric) {
        JsonLdDocument document = RubricLift.toDocument(parsed, rubric); // everything the document can carry
        Project project = new JsonLdModelMapping(rubric.id()).toProject(document);
        RubricProjectLift lift = new RubricProjectLift(rubric, project);
        for (Object root : asRoots(parsed)) {
            lift.overlay(asObject(root), null); // second pass: feature-map entries onto the elements just built
        }
        // Ingress repair (ADR 0013): normalize the fully-built project toward Rubric conformance with the
        // deterministic, convergence-safe repairs — dedup references, clamp multi-valued features to their upper
        // bound — before it enters the repository. Non-repairable violations are left for the validator / a gate.
        return RubricNormalizer.of(rubric).repair(project);
    }

    /**
     * Revisits one JSON object, appending its feature-map entries to the matching project element and descending into
     * containment so deeper owners are reached too.
     *
     * @param expectedType the class this object is declared to be (from a containment target), or {@code null} for a root
     */
    private void overlay(Map<String, Object> object, String expectedType) {
        String className = localName(declaredType(object) != null ? declaredType(object) : expectedType);
        if (className == null) {
            return;
        }
        String id = string(object.get("@id"));
        ModelElement element = id == null ? null : project.element(ModelElementId.fromString(id));
        for (Map.Entry<String, Object> e : object.entrySet()) {
            String name = e.getKey();
            if (isStructural(name)) {
                continue;
            }
            Optional<Feature> feature = rubric.feature(className, name);
            if (feature.isPresent() && feature.get() instanceof FeatureMap map) {
                if (element != null) { // an owner without an @id cannot be located in an id-mode project
                    lowerFeatureMap(element, map, e.getValue());
                }
            } else if (feature.isPresent() && feature.get() instanceof Reference reference && reference.containment()) {
                for (Object child : asList(e.getValue())) {
                    if (child instanceof Map<?, ?>) {
                        overlay(asObject(child), reference.type()); // reach a feature map on a contained child
                    }
                }
            }
        }
    }

    /** Appends one {@link FeatureMapEntry} per array element of a feature-map feature to {@code owner}. */
    private void lowerFeatureMap(ModelElement owner, FeatureMap map, Object value) {
        List<FeatureMapEntry> entries = owner.featureMap(map.name());
        for (Object item : asList(value)) {
            Map<String, Object> single = asObject(item); // each array element is a one-key { "<member>": <value> } object
            for (Map.Entry<String, Object> cell : single.entrySet()) {
                entries.add(entry(owner, map, cell.getKey(), cell.getValue()));
            }
        }
    }

    /** One entry: a datatype value for an {@code attr} member, else a reference (containment children are grafted in). */
    private FeatureMapEntry entry(ModelElement owner, FeatureMap map, String member, Object value) {
        Member declared = map.members().get(member);
        if (declared instanceof Member.Attr) {
            return FeatureMapEntry.datatype(member, value);
        }
        if (declared instanceof Member.Ref ref) {
            return ref.containment()
                    ? FeatureMapEntry.ref(member, graft(asObject(value), ref.type(), owner, map.name()))
                    : FeatureMapEntry.ref(member, ModelElementId.fromString(refId(value)));
        }
        if (declared instanceof Member.Wildcard) {
            // Open content carries its own type — and is containment, so it is owned by this map exactly as a
            // declared containment member is. Getting that wrong strands a wildcard child on the owner's delete.
            return FeatureMapEntry.ref(member, graft(asObject(value), null, owner, map.name()));
        }
        // undeclared member: infer by value shape, like the value-inspection fallback elsewhere.
        if (isRef(value)) {
            return FeatureMapEntry.ref(member, ModelElementId.fromString(refId(value)));
        }
        if (value instanceof Map<?, ?>) {
            return FeatureMapEntry.ref(member, graft(asObject(value), null, owner, map.name()));
        }
        return FeatureMapEntry.datatype(member, value);
    }

    /**
     * Lifts a contained feature-map child through the same pipeline and grafts its elements into the project, returning
     * the child's id. The child is typed from {@code expectedType} when it carries none, and given a minted {@code @id}
     * when it supplies none, so the grafted element and the referencing entry agree on identity.
     *
     * <h2>Why the ownership back-pointer is rewritten afterwards</h2>
     * The child is lifted as its own little document, so {@link JsonLdModelMapping#toProject} gives it that
     * document's root as its owner — {@code @vellum:owner = @vellum:document-root},
     * {@code @vellum:ownerFeature = @vellum:contains}. That root is then dropped on the way in, leaving the child
     * pointing at an element the project does not contain, under a feature that is not the one holding it.
     *
     * <p>Ownership in this mapping is <b>data, not schema</b> — it is how {@code JsonLdEditor} knows what a delete
     * takes with it — so a wrong back-pointer is not cosmetic: the child was unreachable from its real owner and
     * survived that owner's deletion as an orphan, which no invariant reports because an uncontained element is a
     * legal root. Only the subtree's own root is re-pointed; its descendants were lifted relative to it and are
     * already correct.
     */
    private ModelElementId graft(Map<String, Object> child, String expectedType,
                                 ModelElement owner, String ownerFeature) {
        Map<String, Object> seeded = new LinkedHashMap<>(child);
        String id = string(seeded.get("@id"));
        if (id == null) {
            // A durable, non-blank synthetic id: it must pass JsonLdModelMapping.toIri unchanged (a "_:" id would be
            // skolemized to a different stored id), so the grafted element and the referencing entry stay in agreement.
            id = "urn:vellum:rubric-fm:" + (blankCounter++);
            seeded.put("@id", id);
        }
        if (declaredType(seeded) == null && expectedType != null) {
            seeded.put("type", expectedType); // a named-ref member implies the child's type; open content states its own
        }
        Project sub = mapping.toProject(RubricLift.toDocument(seeded, rubric));
        for (ModelElementId elementId : sub.elementIds()) {
            if (!elementId.equals(JsonLdModelMapping.DOCUMENT_ROOT)) {
                project.addElement(sub.element(elementId)); // graft the child subtree, skipping the synthetic root
            }
        }
        // The subtree's root, taken from the sub-document rather than from `id`. The two differ for a blank-node
        // `@id`: the mapping skolemizes `_:x` to a different STORED id, so returning `id` would hand the entry a
        // reference to an element the project does not contain. Reading it back from the sub-document is both the
        // id the entry must carry and the element whose ownership has to be rewritten, so it is read once here.
        ModelElementId graftedId = JsonLdModelMapping.soleRootOf(sub);
        JsonLdModelMapping.recordOwnership(project.element(graftedId), owner.id(), ownerFeature);
        overlay(seeded, expectedType); // the child's own feature maps, now that its element is in the project
        return graftedId;
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    private static boolean isStructural(String key) {
        return key.equals("@id") || key.equals("type") || key.equals("@type") || key.equals("eClass");
    }

    private static String declaredType(Map<String, Object> object) {
        if (object.get("type") != null) {
            return string(object.get("type"));
        }
        if (object.get("@type") != null) {
            return string(object.get("@type"));
        }
        return object.get("eClass") != null ? decouple(string(object.get("eClass"))) : null;
    }

    private static String refId(Object item) {
        return isRef(item) ? string(asObject(item).get("$ref")) : string(item);
    }

    private static boolean isRef(Object item) {
        return item instanceof Map<?, ?> map && map.containsKey("$ref");
    }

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
            throw new IllegalArgumentException("rubric project lift: expected an object, got " + value);
        }
        return (Map<String, Object>) map;
    }
}
