package com.humanfactor.emf.repository.clientkit.jsonld.json;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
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
 * Lifts a <a href="https://jsonapi.org">JSON:API</a> document into a {@link JsonLdDocument} (ADR 0009) — the JSON:API
 * binding <em>source</em>. Unlike house JSON, JSON:API needs no per-field configuration: its profile <b>is</b> the
 * binding — every resource object already carries a {@code type} and {@code id}, and cleanly separates
 * {@code attributes} (datatype) from {@code relationships} (references). It independently answers all three of the
 * facts raw JSON omits, so this source recognizes the fixed structure rather than being configured field-by-field.
 *
 * <p>Because that structure is <em>nested scaffolding</em> ({@code data}/{@code included}/{@code attributes}/
 * {@code relationships}/{@code data}) rather than flat fields, it is a dedicated lifter, not a
 * {@link JsonBinding} for the generic {@link JsonLift} — a deliberate refinement of the sketch, which listed it among
 * the field-role sources. It still lands in the same pipeline: the {@link JsonLdDocument} projects to a {@code Project}
 * through {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping}.
 *
 * <p><b>Mapping.</b> A resource's global identity is {@code type + "/" + id} (JSON:API ids are unique per type), so a
 * relationship's {@code {type,id}} resource-identifier resolves to the same composed id. {@code data} (a single
 * resource or an array) and {@code included} (side-loaded resources) all become nodes; {@code attributes} become
 * datatype attributes; {@code relationships} become references (to-one, or a to-many set). A resource with no {@code id}
 * (a client-generated resource) is given a blank id, which the mapper skolemizes.
 */
public final class JsonApi {

    private int blankCounter;

    private JsonApi() {
    }

    /** Parses JSON:API text and lifts it, under the schema/ontology IRI {@code metamodelId}. */
    public static JsonLdDocument toDocument(String jsonText, String metamodelId) {
        return toDocument(Json.parse(jsonText), metamodelId);
    }

    /** Lifts an already-parsed JSON:API document. */
    public static JsonLdDocument toDocument(Object parsed, String metamodelId) {
        JsonApi api = new JsonApi();
        List<Node> nodes = new ArrayList<>();
        Map<String, Object> document = asObject(parsed);
        api.collectResources(document.get("data"), nodes);          // the primary data
        if (document.get("included") instanceof List<?> included) { // side-loaded resources
            for (Object resource : included) {
                nodes.add(api.resource(asObject(resource)));
            }
        }
        return new JsonLdDocument(metamodelId, nodes);
    }

    private void collectResources(Object data, List<Node> out) {
        if (data instanceof List<?> list) {
            for (Object resource : list) {
                out.add(resource(asObject(resource)));
            }
        } else if (data instanceof Map<?, ?>) {
            out.add(resource(asObject(data)));
        }
        // null / absent data → no primary resources
    }

    private Node resource(Map<String, Object> resource) {
        String type = string(resource.get("type"));
        String id = resource.get("id") != null ? type + "/" + string(resource.get("id")) : "_:api" + (blankCounter++);
        List<Property> properties = new ArrayList<>();
        if (resource.get("attributes") instanceof Map<?, ?> attributes) {
            for (Map.Entry<String, Object> attribute : asObject(attributes).entrySet()) {
                properties.add(attributeProperty(attribute.getKey(), attribute.getValue()));
            }
        }
        if (resource.get("relationships") instanceof Map<?, ?> relationships) {
            for (Map.Entry<String, Object> relationship : asObject(relationships).entrySet()) {
                Object linkage = relationship.getValue() instanceof Map<?, ?> rel ? asObject(rel).get("data") : null;
                properties.add(relationshipProperty(relationship.getKey(), linkage));
            }
        }
        return new Node(id, type, properties);
    }

    /** An {@code attributes} member: a scalar, or a JSON array (ordered), of datatype values. */
    private static Property attributeProperty(String name, Object value) {
        List<Value> values = new ArrayList<>();
        for (Object scalar : asList(value)) {
            values.add(new Literal(scalar));
        }
        return new Property(name, value instanceof List, values);
    }

    /** A relationship: its {@code data} resource-identifier(s) become reference(s); a to-many is an unordered set. */
    private static Property relationshipProperty(String name, Object linkage) {
        List<Value> references = new ArrayList<>();
        if (linkage != null) {
            for (Object identifier : asList(linkage)) {
                Map<String, Object> resourceId = asObject(identifier);
                references.add(new Ref(string(resourceId.get("type")) + "/" + string(resourceId.get("id"))));
            }
        }
        return new Property(name, false, references); // JSON:API relationships are sets, not ordered lists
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
            throw new IllegalArgumentException("JSON:API: expected an object, got " + value);
        }
        return (Map<String, Object>) map;
    }
}
