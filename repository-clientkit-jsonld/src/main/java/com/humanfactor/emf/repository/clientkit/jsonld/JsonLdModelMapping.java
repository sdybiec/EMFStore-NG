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
import java.util.Optional;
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
 * embedded nodes becomes a reference feature; a predicate mixing both keeps its literals in the many-valued attribute
 * and its node values in the reference list, with a recorded value-order <em>shape</em> so the interleaving round-trips.
 * Because RDF is a flat graph with no single tree, {@link #toProject} synthesizes a containment root
 * ({@link #DOCUMENT_ROOT}) that owns the top-level nodes; embedding supplies containment below it. Containment is
 * tracked <em>per node</em> (each node records the owner that embedded it), so a predicate may freely mix embedded and
 * referenced children — {@link #toModel} re-embeds a child under its recorded owner and emits every other occurrence as
 * a bare reference.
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
 * <p><b>Blank nodes.</b> A node whose {@code @id} is a blank label ({@code _:b0}) is <b>skolemized</b> to a
 * deterministic, reversible Skolem URN ({@code urn:vellum:genid:b0}) so it has a durable IRI in the versioned graph;
 * {@link #toModel} de-skolemizes it back to the blank label. This gives a blank node stable identity <em>within</em> the
 * project (references, operations, round-trip all work), but cannot match a blank node across a fresh re-import of an
 * externally-edited document — that is inherent to blank nodes, exactly the anonymous-JSON identity gap.
 */
public final class JsonLdModelMapping implements ModelMapper<JsonLdDocument> {

    // Reserved names live under the "@vellum:" namespace: an expanded JSON-LD predicate is an absolute IRI and an
    // "@"-prefixed key is a JSON-LD keyword, so "@vellum:*" cannot collide with real predicates/types — and isReserved
    // recognizes it to skip these internal features when reconstructing a node.
    private static final String RESERVED = "@vellum:";

    /** The synthetic containment spine root: owns every top-level node (adaptation #2). Reserved, never real data. */
    public static final ModelElementId DOCUMENT_ROOT = ModelElementId.fromString(RESERVED + "document-root");

    private static final String DOCUMENT_TYPE = RESERVED + "Document";
    static final String CONTAINS = RESERVED + "contains";      // the root's containment feature (shared with JsonLdEditor)
    private static final String UNTYPED = RESERVED + "untyped";        // element type for a node with no @type
    static final String RK_OWNER = RESERVED + "owner";         // id of the element that embedded this node
    static final String RK_OWNER_FEATURE = RESERVED + "ownerFeature"; // the predicate it was embedded under
    static final String RK_ORDERED = RESERVED + "ordered";     // space-joined @list predicates (shared with JsonLdEditor)
    private static final String SHAPE_PREFIX = RESERVED + "shape:";     // per mixed predicate: 'L'/'N' value order

    // A blank node (@id "_:label") has no stable identity, so it is skolemized to a deterministic, reversible Skolem
    // URN before it becomes a ModelElementId — giving it a durable IRI in the versioned graph. Reversible by prefix, so
    // toModel restores the original blank label with no side metadata. (Matching a blank node across a fresh re-import
    // of an externally-edited document is still impossible — the inherent blank-node limitation, same as anonymous JSON.)
    private static final String BLANK_PREFIX = "_:";
    private static final String SKOLEM_PREFIX = "urn:vellum:genid:";

    /** JSON {@code @id} → the id stored in the Project: a blank node is skolemized, an IRI passes through. */
    private static String toIri(String jsonId) {
        return jsonId.startsWith(BLANK_PREFIX) ? SKOLEM_PREFIX + jsonId.substring(BLANK_PREFIX.length()) : jsonId;
    }

    /** Stored id → JSON {@code @id}: a Skolem URN is de-skolemized back to its blank label, an IRI passes through. */
    private static String fromIri(String storedId) {
        return storedId.startsWith(SKOLEM_PREFIX) ? BLANK_PREFIX + storedId.substring(SKOLEM_PREFIX.length()) : storedId;
    }

    private final String contextId;

    public JsonLdModelMapping(String contextId) {
        this.contextId = Objects.requireNonNull(contextId, "contextId");
    }

    @Override
    public String metamodelId() {
        return contextId;
    }

    /**
     * {@code jsonld:<contextId>}. A Rubric-described document reports the same scheme with the Rubric's id, because
     * the scheme says what the content <em>is</em> — a JSON-LD graph — and the identifier is what resolves the schema
     * that describes it.
     */
    @Override
    public com.humanfactor.emf.repository.clientkit.mapping.ContentType contentType() {
        return com.humanfactor.emf.repository.clientkit.mapping.ContentType.of(
                com.humanfactor.emf.repository.clientkit.mapping.ContentType.SCHEME_JSONLD, contextId);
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
        ModelElementId id = ModelElementId.fromString(toIri(node.id())); // skolemize a blank node's @id
        ModelElement element = ModelElement.create(id, node.type() == null ? UNTYPED : node.type());
        project.addElement(element);
        element.setAttribute(RK_OWNER, ownerId.value());
        element.setAttribute(RK_OWNER_FEATURE, ownerFeature);

        List<String> orderedFeatures = new ArrayList<>();
        for (Property property : node.properties()) {
            if (property.values().isEmpty()) {
                continue;
            }
            boolean hasLiteral = property.values().stream().anyMatch(v -> v instanceof Literal);
            boolean hasNode = property.values().stream().anyMatch(v -> v instanceof Ref || v instanceof Embedded);
            if (hasLiteral && hasNode) {
                writeMixedProperty(project, element, id, property); // literals + node values under one predicate
            } else if (hasLiteral) {
                writeLiteralProperty(element, property); // one attribute value, or a many-valued attribute list
            } else {
                for (Value value : property.values()) {
                    writeNodeValue(project, element, id, property.predicate(), value);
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

    /**
     * A predicate whose values mix literals and node references. Literals go to the many-valued attribute, node values
     * to the reference list, and a per-predicate <b>shape</b> string ({@code L}=literal, {@code N}=node, in order) is
     * recorded so {@link #readNode} reconstructs the exact interleaving — the general case that a pure-literal or
     * pure-node predicate specializes.
     */
    private void writeMixedProperty(InMemoryProject project, ModelElement element, ModelElementId id, Property property) {
        StringBuilder shape = new StringBuilder(property.values().size());
        for (Value value : property.values()) {
            if (value instanceof Literal literal) {
                element.attributeValues(property.predicate()).add(encodeLiteral(literal));
                shape.append('L');
            } else {
                writeNodeValue(project, element, id, property.predicate(), value);
                shape.append('N');
            }
        }
        element.setAttribute(shapeKey(property.predicate()), shape.toString());
    }

    /** Appends one node value (a bare {@link Ref} or an {@link Embedded} child) to {@code predicate}'s reference list. */
    private void writeNodeValue(InMemoryProject project, ModelElement element, ModelElementId ownerId, String predicate,
                                Value value) {
        if (value instanceof Ref ref) {
            element.references(predicate).add(ModelElementId.fromString(toIri(ref.id()))); // skolemize a blank ref
        } else if (value instanceof Embedded embedded) {
            element.references(predicate).add(writeNode(project, embedded.node(), ownerId, predicate));
        }
    }

    // A tagged literal (@type or @language) is encoded into one codec-safe, self-describing string so per-value tags
    // survive storage and the binary codec (which expects scalar attribute values); an untagged literal is stored as
    // its native value. Format: "@vellum:lit:" + ('L'|'T') + ':' + tagLength + ':' + tag + lexicalValue.
    private static final String LITERAL_ENVELOPE = RESERVED + "lit:";

    // Package-private: the editor encodes a tagged literal to the same envelope so a tagged value stores and reads back
    // through the ordinary literal path (an untagged literal is returned as its native scalar).
    static Object encodeLiteral(Literal literal) {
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

    /**
     * Lowers a single element and the containment subtree it owns to a {@link Node} — the same encoding {@link #toModel}
     * uses per root, exposed for a caller that must render an element living <em>off</em> the document containment spine.
     * A Rubric feature map holds its contained children that way (they are reachable only through the map's entries, not
     * the {@code @vellum:contains} root), so {@code RubricProjectLower} lowers each such child through this seam.
     */
    public Node nodeOf(Project project, ModelElementId id) {
        return readNode(project, id);
    }

    private Node readNode(Project project, ModelElementId id) {
        ModelElement element = project.element(id);
        String type = UNTYPED.equals(element.type()) ? null : element.type();
        Set<String> orderedFeatures = split(element.getAttribute(RK_ORDERED));
        Map<String, String> shapes = shapesOf(element); // predicate -> 'L'/'N' interleaving, for mixed predicates

        List<Property> properties = new ArrayList<>();
        // Pure single-valued literals (mixed predicates store their literals in the many-valued list, never here).
        for (Map.Entry<String, Object> attribute : element.attributes().entrySet()) {
            if (!isReserved(attribute.getKey())) {
                properties.add(new Property(attribute.getKey(), orderedFeatures.contains(attribute.getKey()),
                        List.of(decodeLiteral(attribute.getValue()))));
            }
        }
        // Pure many-valued literals (skip a predicate that is mixed — reconstructed below).
        for (Map.Entry<String, List<Object>> multi : element.allMultiAttributes().entrySet()) {
            if (isReserved(multi.getKey()) || shapes.containsKey(multi.getKey()) || multi.getValue().isEmpty()) {
                continue; // an emptied many-valued feature is absent, symmetric with toProject skipping empties
            }
            List<Value> values = new ArrayList<>();
            for (Object literal : multi.getValue()) {
                values.add(decodeLiteral(literal));
            }
            properties.add(new Property(multi.getKey(), orderedFeatures.contains(multi.getKey()), values));
        }
        // Pure node-valued predicates (skip a predicate that is mixed — reconstructed below).
        for (Map.Entry<String, List<ModelElementId>> reference : element.allReferences().entrySet()) {
            String predicate = reference.getKey();
            if (isReserved(predicate) || shapes.containsKey(predicate) || reference.getValue().isEmpty()) {
                continue; // an emptied reference feature is absent, symmetric with toProject skipping empties
            }
            List<Value> values = new ArrayList<>();
            for (ModelElementId childId : reference.getValue()) {
                values.add(nodeValue(project, id, predicate, childId));
            }
            properties.add(new Property(predicate, orderedFeatures.contains(predicate), values));
        }
        // Mixed predicates: interleave the literal and node lists back into their recorded order.
        for (Map.Entry<String, String> shape : shapes.entrySet()) {
            properties.add(readMixedProperty(project, element, id, shape.getKey(), shape.getValue(),
                    orderedFeatures.contains(shape.getKey())));
        }
        return new Node(fromIri(id.value()), type, properties); // de-skolemize a blank node's @id
    }

    /** Reconstructs a mixed predicate by walking its shape, popping from the literal or node list per {@code L}/{@code N}. */
    private Property readMixedProperty(Project project, ModelElement element, ModelElementId id, String predicate,
                                       String shape, boolean ordered) {
        java.util.Iterator<Object> literals = element.attributeValues(predicate).iterator();
        java.util.Iterator<ModelElementId> nodes = element.references(predicate).iterator();
        List<Value> values = new ArrayList<>(shape.length());
        for (int i = 0; i < shape.length(); i++) {
            values.add(shape.charAt(i) == 'L'
                    ? decodeLiteral(literals.next())
                    : nodeValue(project, id, predicate, nodes.next()));
        }
        return new Property(predicate, ordered, values);
    }

    /** One node value: an {@link Embedded} child when this node owns it, else a bare {@link Ref}. */
    private Value nodeValue(Project project, ModelElementId parent, String predicate, ModelElementId childId) {
        return ownsChild(project, parent, predicate, childId)
                ? new Embedded(readNode(project, childId))   // this node embedded the child -> containment
                : new Ref(fromIri(childId.value()));         // owned elsewhere, or dangling -> cross-reference
    }

    /** The mixed-predicate shapes recorded on {@code element}: predicate -> the {@code L}/{@code N} value order. */
    private static Map<String, String> shapesOf(ModelElement element) {
        Map<String, String> shapes = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Object> attribute : element.attributes().entrySet()) {
            if (attribute.getKey().startsWith(SHAPE_PREFIX)) {
                shapes.put(attribute.getKey().substring(SHAPE_PREFIX.length()), (String) attribute.getValue());
            }
        }
        return shapes;
    }

    /** The reserved attribute name holding the {@code L}/{@code N} interleaving shape for a mixed predicate (shared with JsonLdEditor). */
    static String shapeKey(String predicate) {
        return SHAPE_PREFIX + predicate;
    }

    /**
     * The id of the sole top-level node of a project {@link #toProject} produced from a single-root document.
     *
     * <p>Exists so a caller that maps one node as its own little document can find what it just mapped without
     * reconstructing the stored id from the JSON {@code @id}. Those two differ: a blank {@code _:x} is skolemized
     * on the way in, so a caller that reassembled the id itself would name an element the project does not contain.
     * The root feature this reads is the mapping's own, and stays its own.
     */
    public static ModelElementId soleRootOf(Project subDocument) {
        List<ModelElementId> roots = subDocument.element(DOCUMENT_ROOT).references(CONTAINS);
        if (roots.size() != 1) {
            throw new IllegalArgumentException("expected a single-root document, found " + roots.size() + " roots");
        }
        return roots.get(0);
    }

    /**
     * Records that {@code owner} contains {@code child} via {@code feature} — the back-pointer this mapping keeps
     * ownership in.
     *
     * <p>Public, and only because containment here is <b>data rather than schema</b>. A caller that grafts an
     * element into a project it did not itself map has to say who owns it, or the element is unreachable from its
     * owner and survives that owner's deletion as an orphan — which no invariant reports, since an element with no
     * container is a legal root. {@code RubricProjectLift} is that caller: a feature-map child is lifted as its own
     * document and arrives owned by that document's root. Exposed as a named operation rather than by widening the
     * two attribute keys, so the reason travels with the call.
     */
    public static void recordOwnership(ModelElement child, ModelElementId owner, String feature) {
        child.setAttribute(RK_OWNER, owner.value());
        child.setAttribute(RK_OWNER_FEATURE, feature);
    }

    /** What a node records about its container: which element embedded it, and under which predicate. */
    public record RecordedOwner(ModelElementId owner, String feature) {
    }

    /**
     * The owner {@code child} records, or empty when it records none — a root, or a node nothing embedded.
     *
     * <p>Public for the same reason {@link #recordOwnership} is, and for its mirror image. That method exists so a
     * caller grafting an element can <em>say</em> who owns it; this one exists so a reader can <em>check</em> the
     * claim. Containment here is data rather than schema, and a claim nobody validates is how an element ends up
     * naming an owner that does not hold it — visible to nothing, because an element with no container is a legal
     * root. Exposed as a named operation rather than by widening the two attribute keys, so the reason travels with
     * the call.
     */
    public static Optional<RecordedOwner> recordedOwnerOf(ModelElement child) {
        if (child == null
                || !(child.getAttribute(RK_OWNER) instanceof String owner)
                || !(child.getAttribute(RK_OWNER_FEATURE) instanceof String feature)) {
            return Optional.empty();
        }
        return Optional.of(new RecordedOwner(ModelElementId.fromString(owner), feature));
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

    // --- shared with JsonLdEditor (the change-capturing editor) --------------------------------------------------

    /** True when a predicate/type name is an internal {@code @vellum:*} feature the editor must not touch. */
    static boolean isReservedFeature(String feature) {
        return isReserved(feature);
    }

    /** JSON {@code @id} → the id stored in the Project (skolemizing a blank node), for the editor. */
    static ModelElementId storedId(String jsonId) {
        return ModelElementId.fromString(toIri(jsonId));
    }

    /** Stored id → JSON {@code @id} (de-skolemizing a blank node), for the editor. */
    static String jsonId(ModelElementId storedId) {
        return fromIri(storedId.value());
    }

    /**
     * Builds the element subtree for {@code node} embedded under {@code ownerId} via {@code ownerFeature} — using the
     * exact same encoding as {@link #toProject} (skolemized ids, {@code RK_OWNER}/{@code RK_OWNER_FEATURE} back-pointers,
     * literal/reference/containment split) — and returns every created element, the node's own element first. Used by
     * {@link JsonLdEditor} to record a create as an operation rather than re-deriving the encoding.
     */
    List<ModelElement> writeSubtree(Node node, ModelElementId ownerId, String ownerFeature) {
        InMemoryProject scratch = new InMemoryProject();
        ModelElementId rootId = writeNode(scratch, node, ownerId, ownerFeature);
        List<ModelElement> elements = new ArrayList<>();
        elements.add(scratch.element(rootId)); // the node's own element first
        for (ModelElementId id : scratch.elementIds()) {
            if (!id.equals(rootId)) {
                elements.add(scratch.element(id)); // embedded descendants
            }
        }
        return elements;
    }

    private static Set<String> split(Object spaceJoined) {
        if (!(spaceJoined instanceof String s) || s.isBlank()) {
            return Set.of();
        }
        return new HashSet<>(Arrays.asList(s.split(" ")));
    }
}
