package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Value;
import com.humanfactor.emf.repository.transport.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Expands JSON-LD text into a {@link JsonLdDocument} — the upstream companion to {@link JsonLdModelMapping} (ADR 0009):
 * text → {@code JsonLdDocument} → {@code Project}. Built on the transport's dependency-free {@link Json} parser, so the
 * JSON-LD layer stays free of any external library.
 *
 * <p>It applies the document's {@code @context} to expand compact terms to IRIs and normalize values, covering a
 * practical subset of JSON-LD:
 * <ul>
 *   <li>an inline object {@code @context} (or a string that is the schema IRI), with {@code @vocab}, {@code @base},
 *       a default {@code @language}, prefix expansion ({@code prefix:suffix}), and per-term definitions carrying
 *       {@code @id}, {@code @type} ({@code @id} for a reference, or a datatype IRI for coercion), {@code @container}
 *       ({@code @list}/{@code @set}), and {@code @language};</li>
 *   <li>a top-level node object, or {@code {"@context":…, "@graph":[…]}};</li>
 *   <li>value forms: a scalar literal, {@code {"@value":…,"@type"/"@language":…}}, a {@code {"@id":…}} reference, a
 *       nested node (embedding), an array (a set), and {@code {"@list":[…]}} or a {@code @container:@list} term (a
 *       list);</li>
 *   <li>a node with no {@code @id} is assigned a fresh blank label ({@code _:b0}) — which {@link JsonLdModelMapping}
 *       then skolemizes.</li>
 * </ul>
 *
 * <p><b>Out of scope</b> (documented, not architectural): remote or array {@code @context}s, scoped/​property-scoped
 * contexts, multiple {@code @type}s per node (the first is taken), {@code @reverse}/{@code @nest}/{@code @index},
 * {@code @container:@language}/{@code @index}, and named graphs. For those, an upstream full JSON-LD processor can
 * produce expanded JSON that {@link #expandExpanded} maps directly.
 */
public final class JsonLdExpander {

    private final Context context;
    private final String metamodelId;
    private int blankCounter;

    private JsonLdExpander(Context context, String metamodelId) {
        this.context = context;
        this.metamodelId = metamodelId;
    }

    /**
     * Expands {@code jsonText} into a {@link JsonLdDocument} whose {@link JsonLdDocument#contextId() context id} is
     * {@code metamodelId} (the schema/ontology IRI Vellum persists). The document's own {@code @context} drives term
     * expansion.
     */
    public static JsonLdDocument expand(String jsonText, String metamodelId) {
        Object parsed = Json.parse(jsonText);
        if (!(parsed instanceof Map<?, ?> top)) {
            throw new IllegalArgumentException("JSON-LD: top level must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) top;
        Context context = Context.from(root.get("@context"));
        JsonLdExpander expander = new JsonLdExpander(context, metamodelId);
        return new JsonLdDocument(metamodelId, expander.expandTopLevel(root));
    }

    /**
     * Expands {@code jsonText} whose string {@code @context} is also the schema IRI (so it serves as the metamodel id).
     * Convenience over {@link #expand(String, String)} for the common single-remote-context document.
     */
    public static JsonLdDocument expand(String jsonText) {
        Object parsed = Json.parse(jsonText);
        if (!(parsed instanceof Map<?, ?> top) || !(top.get("@context") instanceof String contextIri)) {
            throw new IllegalArgumentException("JSON-LD: expand(text) needs a string @context; use expand(text, id)");
        }
        return expand(jsonText, contextIri);
    }

    private List<Node> expandTopLevel(Map<String, Object> root) {
        List<Node> nodes = new ArrayList<>();
        if (root.get("@graph") instanceof List<?> graph) {
            for (Object node : graph) {
                nodes.add(expandNode(asObject(node)));
            }
        } else {
            nodes.add(expandNode(root));
        }
        return nodes;
    }

    private Node expandNode(Map<String, Object> object) {
        String id = object.get("@id") instanceof String rawId
                ? context.expandIri(rawId, false)
                : "_:b" + (blankCounter++); // no @id — a blank node
        String type = firstType(object.get("@type"));

        List<Property> properties = new ArrayList<>();
        for (Map.Entry<String, Object> entry : object.entrySet()) {
            if (entry.getKey().startsWith("@")) {
                continue; // keywords (@id/@type/@context/@graph) are not predicates
            }
            String predicate = context.expandIri(entry.getKey(), true);
            TermDef term = context.term(entry.getKey());
            boolean list = "@list".equals(term.container()) || entry.getValue() instanceof Map<?, ?> m
                    && m.containsKey("@list");
            properties.add(new Property(predicate, list, expandValues(entry.getValue(), term)));
        }
        return new Node(id, type, properties);
    }

    private List<Value> expandValues(Object raw, TermDef term) {
        Object body = raw;
        if (raw instanceof Map<?, ?> m && m.containsKey("@list")) {
            body = m.get("@list"); // a @list wraps its ordered elements
        }
        List<Value> values = new ArrayList<>();
        for (Object element : asList(body)) {
            values.add(expandValue(element, term));
        }
        return values;
    }

    private Value expandValue(Object element, TermDef term) {
        if (element instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> object = (Map<String, Object>) map;
            if (object.containsKey("@value")) {
                return literalOf(object.get("@value"),
                        object.get("@type") instanceof String dt ? context.expandIri(dt, true) : term.typeMapping(),
                        object.get("@language") instanceof String lang ? lang : term.language());
            }
            if (object.size() == 1 && object.containsKey("@id")) {
                return new Ref(context.expandIri((String) object.get("@id"), false)); // bare reference
            }
            return new Embedded(expandNode(object)); // a nested node — containment
        }
        if (element instanceof String s && "@id".equals(term.typeMapping())) {
            return new Ref(context.expandIri(s, false)); // a term coerced to a reference
        }
        return literalOf(element, isDatatype(term.typeMapping()) ? term.typeMapping() : null, term.language());
    }

    private static Value literalOf(Object value, String datatype, String language) {
        // A language tag only applies to a string; a datatype and a language are mutually exclusive.
        if (language != null && value instanceof String) {
            return new Literal(value, null, language);
        }
        return new Literal(value, datatype, null);
    }

    private String firstType(Object type) {
        if (type instanceof String s) {
            return context.expandIri(s, true);
        }
        if (type instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof String s) {
            return context.expandIri(s, true); // first @type only (documented)
        }
        return null;
    }

    private static boolean isDatatype(String typeMapping) {
        return typeMapping != null && !"@id".equals(typeMapping);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("JSON-LD: expected a node object, got " + value);
        }
        return (Map<String, Object>) map;
    }

    private static List<Object> asList(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        List<Object> single = new ArrayList<>(1);
        single.add(value);
        return single;
    }

    // --- the context ---------------------------------------------------------------------------------------------

    /** One term's definition: its IRI, an optional {@code @type} mapping, {@code @container}, and {@code @language}. */
    private record TermDef(String iri, String typeMapping, String container, String language) {
        static final TermDef NONE = new TermDef(null, null, null, null);
    }

    /** The active context: term definitions, prefixes, and the {@code @vocab}/{@code @base}/default-language IRIs. */
    private static final class Context {
        private final Map<String, TermDef> terms = new LinkedHashMap<>();
        private final Map<String, String> prefixes = new LinkedHashMap<>();
        private String vocab;
        private String base;
        private String defaultLanguage;

        static Context from(Object rawContext) {
            Context context = new Context();
            if (rawContext instanceof String) {
                return context; // a remote/string context: its terms are not resolved here (out of scope) — @id/@type pass through
            }
            if (!(rawContext instanceof Map<?, ?> map)) {
                return context;
            }
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = (String) entry.getKey();
                Object value = entry.getValue();
                switch (key) {
                    case "@vocab" -> context.vocab = (String) value;
                    case "@base" -> context.base = (String) value;
                    case "@language" -> context.defaultLanguage = (String) value;
                    default -> context.define(key, value);
                }
            }
            return context;
        }

        private void define(String term, Object definition) {
            if (definition instanceof String iri) {
                terms.put(term, new TermDef(iri, null, null, null));
                prefixes.put(term, iri);
            } else if (definition instanceof Map<?, ?> def) {
                String iri = (String) def.get("@id"); // may be null — then expandIri routes the term through @vocab
                terms.put(term, new TermDef(iri,
                        (String) def.get("@type"), (String) def.get("@container"), (String) def.get("@language")));
                if (iri != null) {
                    prefixes.put(term, iri);
                }
            }
        }

        TermDef term(String term) {
            return terms.getOrDefault(term, TermDef.NONE);
        }

        /** Expands a term/CURIE/IRI to an absolute IRI; {@code vocabRelative} chooses {@code @vocab} vs {@code @base}. */
        String expandIri(String value, boolean vocabRelative) {
            if (value == null || value.startsWith("@")) {
                return value; // null or a keyword
            }
            TermDef defined = terms.get(value);
            if (defined != null && defined.iri() != null) {
                return defined.iri(); // a defined term maps to its IRI
            }
            int colon = value.indexOf(':');
            if (colon > 0) {
                String prefix = value.substring(0, colon);
                String suffix = value.substring(colon + 1);
                if (suffix.startsWith("//")) {
                    return value; // an absolute IRI (scheme://…)
                }
                String prefixIri = prefixes.get(prefix);
                if (prefixIri != null) {
                    return prefixIri + suffix; // a compact IRI (CURIE)
                }
                return value; // an absolute IRI with an unknown scheme (e.g. urn:, mailto:)
            }
            String baseIri = vocabRelative ? vocab : base;
            return baseIri != null ? baseIri + value : value;
        }
    }
}
