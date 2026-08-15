package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The JSON-LD implementation of the framework-neutral {@link ModelMapper} seam (ADR 0008/0009): projects a
 * {@link JsonLdDocument} to and from a Vellum {@link Project}. {@link #metamodelId()} is the document's
 * {@code @context} IRI — the id Vellum persists so checkout/open resolves this mapper without prompting.
 *
 * <p><b>The mapping.</b> Each JSON-LD node becomes a {@link ModelElement}: its {@code @id} IRI is the
 * {@link ModelElementId} (identity — the gate — satisfied natively), its {@code @type} the element type. A predicate
 * whose values are literals becomes an attribute; a predicate whose values are node references ({@code {"@id":…}}) or
 * embedded nodes becomes a reference feature. Because RDF is a flat graph with no single tree, {@link #toProject}
 * synthesizes a containment root ({@link #DOCUMENT_ROOT}) that owns the top-level nodes; embedding supplies containment
 * below it. Containment is tracked <em>per node</em> (each node records the owner that embedded it), so a predicate may
 * freely mix embedded and referenced children — {@link #toModel} re-embeds a child under its recorded owner and emits
 * every other occurrence as a bare reference.
 *
 * <p><b>Ordering (ADR 0009 adaptation #1).</b> RDF multi-valued predicates are unordered sets; only an {@code @list}
 * is ordered. Reference features remember their {@code @list}-ness so {@link #toModel} re-emits it, and
 * {@link #conflictPolicy(JsonLdDocument)} derives a {@link FeatureConflictPolicy} that declares every reference
 * predicate unordered unless it appeared as an {@code @list} — the inverse of EMF's ordered-by-default.
 *
 * <p><b>v1 scope.</b> Nodes must be IRI-identified (blank nodes must be skolemized upstream). A literal predicate is
 * single-valued and a datatype's language/type tag is not retained; a predicate is homogeneous (all literals, or all
 * node-valued). These are documented increments, not architectural limits.
 */
public final class JsonLdModelMapping implements ModelMapper<JsonLdDocument> {

    // Reserved names live under the "@vellum:" namespace: an expanded JSON-LD predicate is an absolute IRI and an
    // "@"-prefixed key is a JSON-LD keyword, so "@vellum:*" cannot collide with real predicates/types — and isReserved
    // recognizes it to skip these internal features when reconstructing a node.
    private static final String RESERVED = "@vellum:";

    /** The synthetic containment spine root: owns every top-level node (adaptation #2). Reserved, never real data. */
    public static final ModelElementId DOCUMENT_ROOT = ModelElementId.fromString(RESERVED + "document-root");

    private static final String DOCUMENT_TYPE = RESERVED + "Document";
    private static final String CONTAINS = RESERVED + "contains";      // the root's containment feature
    private static final String UNTYPED = RESERVED + "untyped";        // element type for a node with no @type
    private static final String RK_OWNER = RESERVED + "owner";         // id of the element that embedded this node
    private static final String RK_OWNER_FEATURE = RESERVED + "ownerFeature"; // the predicate it was embedded under
    private static final String RK_ORDERED = RESERVED + "ordered";     // space-joined @list reference predicates

    private final String contextId;

    public JsonLdModelMapping(String contextId) {
        this.contextId = Objects.requireNonNull(contextId, "contextId");
    }

    @Override
    public String metamodelId() {
        return contextId;
    }

    // --- framework model -> neutral Project (share / commit) ----------------------------------------------------

    @Override
    public Project toProject(JsonLdDocument model) {
        InMemoryProject project = new InMemoryProject();
        ModelElement root = ModelElement.create(DOCUMENT_ROOT, DOCUMENT_TYPE);
        project.addElement(root);
        for (Node node : model.roots()) {
            ModelElementId childId = writeNode(project, node, DOCUMENT_ROOT, CONTAINS);
            root.references(CONTAINS).add(childId);
        }
        return project;
    }

    private ModelElementId writeNode(InMemoryProject project, Node node, ModelElementId ownerId, String ownerFeature) {
        ModelElementId id = ModelElementId.fromString(node.id());
        ModelElement element = ModelElement.create(id, node.type() == null ? UNTYPED : node.type());
        project.addElement(element);
        element.setAttribute(RK_OWNER, ownerId.value());
        element.setAttribute(RK_OWNER_FEATURE, ownerFeature);

        List<String> orderedFeatures = new ArrayList<>();
        for (Property property : node.properties()) {
            if (property.values().isEmpty()) {
                continue;
            }
            if (property.values().get(0) instanceof Literal literal) {
                element.setAttribute(property.predicate(), literal.value()); // single-valued literal (v1)
                continue;
            }
            for (Value value : property.values()) {
                if (value instanceof Ref ref) {
                    element.references(property.predicate()).add(ModelElementId.fromString(ref.id()));
                } else if (value instanceof Embedded embedded) {
                    ModelElementId childId = writeNode(project, embedded.node(), id, property.predicate());
                    element.references(property.predicate()).add(childId);
                }
            }
            if (property.ordered()) {
                orderedFeatures.add(property.predicate());
            }
        }
        if (!orderedFeatures.isEmpty()) {
            element.setAttribute(RK_ORDERED, String.join(" ", orderedFeatures));
        }
        return id;
    }

    // --- neutral Project -> framework model (checkout / open) ---------------------------------------------------

    @Override
    public JsonLdDocument toModel(Project project) {
        ModelElement root = project.element(DOCUMENT_ROOT);
        if (root == null) {
            throw new IllegalArgumentException("not a JSON-LD-mapped project: missing document root " + DOCUMENT_ROOT);
        }
        List<Node> roots = new ArrayList<>();
        for (ModelElementId childId : root.references(CONTAINS)) {
            roots.add(readNode(project, childId));
        }
        return new JsonLdDocument(contextId, roots);
    }

    private Node readNode(Project project, ModelElementId id) {
        ModelElement element = project.element(id);
        String type = UNTYPED.equals(element.type()) ? null : element.type();
        Set<String> orderedFeatures = split(element.getAttribute(RK_ORDERED));

        List<Property> properties = new ArrayList<>();
        for (Map.Entry<String, Object> attribute : element.attributes().entrySet()) {
            if (!isReserved(attribute.getKey())) {
                properties.add(new Property(attribute.getKey(), false, List.of(new Literal(attribute.getValue()))));
            }
        }
        for (Map.Entry<String, List<ModelElementId>> reference : element.allReferences().entrySet()) {
            String predicate = reference.getKey();
            if (isReserved(predicate)) {
                continue;
            }
            List<Value> values = new ArrayList<>();
            for (ModelElementId childId : reference.getValue()) {
                values.add(ownsChild(project, id, predicate, childId)
                        ? new Embedded(readNode(project, childId))   // this node embedded the child -> containment
                        : new Ref(childId.value()));                 // owned elsewhere, or dangling -> cross-reference
            }
            properties.add(new Property(predicate, orderedFeatures.contains(predicate), values));
        }
        return new Node(id.value(), type, properties);
    }

    /** True when {@code parent} is the recorded owner of {@code childId} via {@code predicate} (so it embedded it). */
    private static boolean ownsChild(Project project, ModelElementId parent, String predicate, ModelElementId childId) {
        ModelElement child = project.element(childId);
        return child != null
                && parent.value().equals(child.getAttribute(RK_OWNER))
                && predicate.equals(child.getAttribute(RK_OWNER_FEATURE));
    }

    // --- companion: the per-feature conflict policy (adaptation #1) ---------------------------------------------

    /**
     * A {@link FeatureConflictPolicy} for {@code model}: every reference predicate is <b>unordered</b> (an RDF set)
     * unless it appeared as an {@code @list} anywhere, in which case it is <b>ordered</b>. Consumed where merges run,
     * so concurrent edits to an RDF-set predicate do not raise an ordering conflict.
     */
    public FeatureConflictPolicy conflictPolicy(JsonLdDocument model) {
        Set<String> referencePredicates = new HashSet<>();
        Set<String> orderedPredicates = new HashSet<>();
        for (Node root : model.roots()) {
            collectReferencePredicates(root, referencePredicates, orderedPredicates);
        }
        FeatureConflictPolicy.Builder builder = FeatureConflictPolicy.builder();
        for (String predicate : referencePredicates) {
            if (orderedPredicates.contains(predicate)) {
                builder.ordered(predicate);
            } else {
                builder.unordered(predicate);
            }
        }
        return builder.build();
    }

    private static void collectReferencePredicates(Node node, Set<String> referencePredicates,
                                                   Set<String> orderedPredicates) {
        for (Property property : node.properties()) {
            if (property.values().isEmpty() || property.values().get(0) instanceof Literal) {
                continue;
            }
            referencePredicates.add(property.predicate());
            if (property.ordered()) {
                orderedPredicates.add(property.predicate());
            }
            for (Value value : property.values()) {
                if (value instanceof Embedded embedded) {
                    collectReferencePredicates(embedded.node(), referencePredicates, orderedPredicates);
                }
            }
        }
    }

    private static boolean isReserved(String feature) {
        return feature.startsWith(RESERVED);
    }

    private static Set<String> split(Object spaceJoined) {
        if (!(spaceJoined instanceof String s) || s.isBlank()) {
            return Set.of();
        }
        return new HashSet<>(Arrays.asList(s.split(" ")));
    }
}
