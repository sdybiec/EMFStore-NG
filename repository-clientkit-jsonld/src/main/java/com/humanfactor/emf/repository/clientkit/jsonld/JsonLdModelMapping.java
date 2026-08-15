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
 * <p><b>Literals.</b> A literal predicate may be single- or many-valued: a single value maps to an attribute, several
 * to a many-valued attribute (order preserved, and re-emitted as {@code @list} or a set per adaptation #1). A
 * {@code @type} datatype IRI or an {@code @language} tag is retained per value — a tagged literal is encoded into one
 * codec-safe, self-describing scalar (under the reserved {@code @vellum:lit:} prefix) so the tag survives storage and
 * the binary codec; an untagged literal is stored as its native value.
 *
 * <p><b>v1 scope.</b> Nodes must be IRI-identified (blank nodes must be skolemized upstream), and a predicate is
 * homogeneous (all literals, or all node-valued). These are documented increments, not architectural limits.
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
            if (property.values().get(0) instanceof Literal) {
                writeLiteralProperty(element, property); // one attribute value, or a many-valued attribute list
            } else {
                for (Value value : property.values()) {
                    if (value instanceof Ref ref) {
                        element.references(property.predicate()).add(ModelElementId.fromString(ref.id()));
                    } else if (value instanceof Embedded embedded) {
                        ModelElementId childId = writeNode(project, embedded.node(), id, property.predicate());
                        element.references(property.predicate()).add(childId);
                    }
                }
            }
            if (property.ordered()) {
                orderedFeatures.add(property.predicate()); // remembered for @list, literal or reference
            }
        }
        if (!orderedFeatures.isEmpty()) {
            element.setAttribute(RK_ORDERED, String.join(" ", orderedFeatures));
        }
        return id;
    }

    /** A single literal → a single attribute; several literals → a many-valued attribute (spec §4.1), order preserved. */
    private static void writeLiteralProperty(ModelElement element, Property property) {
        List<Value> values = property.values();
        if (values.size() == 1 && values.get(0) instanceof Literal only) {
            element.setAttribute(property.predicate(), encodeLiteral(only));
            return;
        }
        List<Object> multi = element.attributeValues(property.predicate());
        for (Value value : values) {
            if (value instanceof Literal literal) {
                multi.add(encodeLiteral(literal));
            }
        }
    }

    // A tagged literal (@type or @language) is encoded into one codec-safe, self-describing string so per-value tags
    // survive storage and the binary codec (which expects scalar attribute values); an untagged literal is stored as
    // its native value. Format: "@vellum:lit:" + ('L'|'T') + ':' + tagLength + ':' + tag + lexicalValue.
    private static final String LITERAL_ENVELOPE = RESERVED + "lit:";

    private static Object encodeLiteral(Literal literal) {
        if (literal.datatype() == null && literal.language() == null) {
            return literal.value(); // untagged — store the native scalar as-is
        }
        char kind = literal.language() != null ? 'L' : 'T';
        String tag = literal.language() != null ? literal.language() : literal.datatype();
        return LITERAL_ENVELOPE + kind + ':' + tag.length() + ':' + tag + literal.value();
    }

    private static Literal decodeLiteral(Object stored) {
        if (!(stored instanceof String s) || !s.startsWith(LITERAL_ENVELOPE)) {
            return new Literal(stored); // native value, untagged
        }
        String rest = s.substring(LITERAL_ENVELOPE.length());
        char kind = rest.charAt(0);                          // 'L' language, 'T' datatype
        rest = rest.substring(2);                            // skip "L:" / "T:"
        int colon = rest.indexOf(':');
        int tagLength = Integer.parseInt(rest.substring(0, colon));
        String tag = rest.substring(colon + 1, colon + 1 + tagLength);
        String value = rest.substring(colon + 1 + tagLength);
        return kind == 'L' ? new Literal(value, null, tag) : new Literal(value, tag, null);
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
                properties.add(new Property(attribute.getKey(), orderedFeatures.contains(attribute.getKey()),
                        List.of(decodeLiteral(attribute.getValue()))));
            }
        }
        for (Map.Entry<String, List<Object>> multi : element.allMultiAttributes().entrySet()) {
            if (isReserved(multi.getKey())) {
                continue;
            }
            List<Value> values = new ArrayList<>();
            for (Object literal : multi.getValue()) {
                values.add(decodeLiteral(literal));
            }
            properties.add(new Property(multi.getKey(), orderedFeatures.contains(multi.getKey()), values));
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
        Set<String> manyValuedPredicates = new HashSet<>();
        Set<String> orderedPredicates = new HashSet<>();
        for (Node root : model.roots()) {
            collectManyValuedPredicates(root, manyValuedPredicates, orderedPredicates);
        }
        FeatureConflictPolicy.Builder builder = FeatureConflictPolicy.builder();
        for (String predicate : manyValuedPredicates) {
            if (orderedPredicates.contains(predicate)) {
                builder.ordered(predicate);
            } else {
                builder.unordered(predicate);
            }
        }
        return builder.build();
    }

    // Every feature that can carry an ordering conflict — a reference predicate (any arity) or a many-valued literal —
    // is declared, unordered unless it appeared as an @list. A single-valued literal has no ordering and is skipped.
    private static void collectManyValuedPredicates(Node node, Set<String> manyValued, Set<String> ordered) {
        for (Property property : node.properties()) {
            if (property.values().isEmpty()) {
                continue;
            }
            boolean singleLiteral = property.values().size() == 1 && property.values().get(0) instanceof Literal;
            if (singleLiteral) {
                continue;
            }
            manyValued.add(property.predicate());
            if (property.ordered()) {
                ordered.add(property.predicate());
            }
            for (Value value : property.values()) {
                if (value instanceof Embedded embedded) {
                    collectManyValuedPredicates(embedded.node(), manyValued, ordered);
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
