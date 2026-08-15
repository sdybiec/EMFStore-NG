package com.humanfactor.emf.repository.clientkit.jsonld;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * A JSON-LD document in <b>expanded / nested</b> form — the framework model {@link JsonLdModelMapping} projects to and
 * from a Vellum {@code Project} (ADR 0008/0009). It is the JSON-LD analogue of EMF's {@code XMIResource}: a parsed
 * in-memory shape, deliberately independent of any JSON-LD library (parsing a JSON text into this shape — expansion,
 * blank-node skolemization — is upstream and out of scope for the mapper).
 *
 * <p>A document is a {@link #contextId() context id} (the metamodel id) plus a set of top-level {@link Node}s. Each
 * node has an {@code @id} (an IRI — the stable identity), zero or one {@code @type}, and a set of {@link Property}s
 * mapping a predicate to its {@link Value}s. A value is a {@link Literal} (a datatype), a {@link Ref} (a bare
 * {@code {"@id":…}} cross-reference), or an {@link Embedded} node (containment). Nesting is containment; a node is
 * embedded at exactly one place and referenced elsewhere.
 *
 * <p>Two documents are compared for the mapper's round-trip law by {@link #canonical()} — a normalized string in which
 * predicates and unordered value sets are sorted, so the comparison ignores insignificant ordering.
 */
public final class JsonLdDocument {

    private final String contextId;
    private final List<Node> roots;

    public JsonLdDocument(String contextId, List<Node> roots) {
        this.contextId = Objects.requireNonNull(contextId, "contextId");
        this.roots = List.copyOf(roots);
    }

    /** The {@code @context} IRI (or governing ontology / SHACL shape IRI) — the metamodel id Vellum persists. */
    public String contextId() {
        return contextId;
    }

    /** The document's top-level node objects (the roots of the embedding tree). */
    public List<Node> roots() {
        return roots;
    }

    /** A normalized, order-insensitive string form, for round-trip comparison and diagnostics. */
    public String canonical() {
        StringBuilder sb = new StringBuilder("ctx=").append(contextId).append(" roots={");
        roots.stream().sorted(Comparator.comparing(Node::id)).forEach(n -> sb.append(n.canonical()).append(","));
        return sb.append("}").toString();
    }

    @Override
    public String toString() {
        return canonical();
    }

    /** One node object: an {@code @id}, zero or one {@code @type}, and predicate → values. */
    public static final class Node {
        private final String id;
        private final String type; // the @type IRI, or null when the node is untyped
        private final List<Property> properties;

        public Node(String id, String type, List<Property> properties) {
            this.id = Objects.requireNonNull(id, "id");
            this.type = type;
            this.properties = List.copyOf(properties);
        }

        public String id() {
            return id;
        }

        /** The {@code @type} IRI, or {@code null} when the node declares none. */
        public String type() {
            return type;
        }

        public List<Property> properties() {
            return properties;
        }

        String canonical() {
            StringBuilder sb = new StringBuilder("{@id=").append(id).append(" @type=").append(type).append(" ");
            properties.stream().sorted(Comparator.comparing(Property::predicate))
                    .forEach(p -> sb.append(p.canonical()).append(" "));
            return sb.append("}").toString();
        }
    }

    /** One predicate and its values; {@code ordered} distinguishes an {@code @list} from a plain set. */
    public record Property(String predicate, boolean ordered, List<Value> values) {

        public Property {
            Objects.requireNonNull(predicate, "predicate");
            values = List.copyOf(values);
        }

        String canonical() {
            List<String> vs = new ArrayList<>(values.stream().map(Value::canonical).toList());
            if (!ordered) {
                vs.sort(Comparator.naturalOrder()); // an unordered set — order is not significant
            }
            return predicate + (ordered ? "[list]" : "[set]") + "=" + vs;
        }
    }

    /** A predicate value: a literal, a bare reference, or an embedded child node. */
    public sealed interface Value permits Literal, Ref, Embedded {
        String canonical();
    }

    /**
     * A {@code {"@value":…}} value, optionally carrying a {@code @type} datatype IRI <b>or</b> a {@code @language} tag
     * (a JSON-LD literal has at most one). An untagged literal holds the native value (a string/number/boolean); a
     * datatype- or language-tagged literal holds its lexical string value.
     */
    public record Literal(Object value, String datatype, String language) implements Value {

        public Literal {
            if (datatype != null && language != null) {
                throw new IllegalArgumentException("a literal has at most one of @type / @language");
            }
        }

        /** An untagged literal — a plain datatype value with no {@code @type} or {@code @language}. */
        public Literal(Object value) {
            this(value, null, null);
        }

        @Override
        public String canonical() {
            String tag = language != null ? "@" + language : (datatype != null ? "^^" + datatype : "");
            return "L(" + value + tag + ")";
        }
    }

    /** A {@code {"@id":…}} bare cross-reference to another node. */
    public record Ref(String id) implements Value {
        public Ref {
            Objects.requireNonNull(id, "id");
        }

        @Override
        public String canonical() {
            return "R(" + id + ")";
        }
    }

    /** An embedded child node — containment. */
    public record Embedded(Node node) implements Value {
        public Embedded {
            Objects.requireNonNull(node, "node");
        }

        @Override
        public String canonical() {
            return "E(" + node.canonical() + ")";
        }
    }
}
