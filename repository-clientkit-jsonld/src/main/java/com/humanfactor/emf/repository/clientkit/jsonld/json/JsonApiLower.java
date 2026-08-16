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
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lowers a {@link JsonLdDocument} back to a <a href="https://jsonapi.org">JSON:API</a> compound document — the reverse
 * of {@link JsonApi} (ADR 0009), so a project checked out through
 * {@link com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping}'s {@code toModel} becomes JSON:API again.
 *
 * <p>Each node lowers to a resource object: its {@code @type} is the JSON:API {@code type}, and its composed
 * {@code type/id} identity splits back to the bare {@code id} (a node whose id is not so composed — a blank/
 * client-generated resource — lowers with no {@code id}). {@link Literal} properties become {@code attributes} (a
 * scalar, or a JSON array for an ordered/many-valued one); {@link Ref} properties become {@code relationships} (a
 * to-one {@code {type,id}} object for a single ref, a to-many array otherwise), with each reference's {@code type}
 * recovered from the referenced node. Containment ({@link Embedded}) is outside the flat JSON:API profile, so an
 * embedded child is <em>flattened</em> — promoted into {@code included} and replaced by a relationship reference to it,
 * which is the faithful JSON:API encoding of ownership.
 *
 * <p>The compound split is a caller decision: the {@code primaryIds} go in {@code data} (the requested resources), and
 * every other node lands in {@code included} (the side-load). One primary lowers {@code data} to a single object; more
 * than one, to an array — mirroring a to-one fetch versus a collection. The {@code toJson(document)} convenience treats
 * every root as primary (a flat collection, no {@code included}).
 *
 * <p>Round-trips with {@link JsonApi}: {@code lower(lift(json)) ≡ json} for a compound document whose {@code data} nodes
 * are named as the primaries.
 */
public final class JsonApiLower {

    private final Map<String, String> typeById = new LinkedHashMap<>(); // composed id -> @type, to split references
    private final List<Node> allNodes = new ArrayList<>();              // roots plus flattened embedded children

    private JsonApiLower(JsonLdDocument document) {
        for (Node root : document.roots()) {
            flatten(root);
        }
    }

    /** Lowers {@code document} to a JSON:API compound document; {@code primaryIds} become {@code data}, the rest {@code included}. */
    public static Object toJson(JsonLdDocument document, Collection<String> primaryIds) {
        return new JsonApiLower(document).build(new LinkedHashSet<>(primaryIds));
    }

    /** Lowers {@code document} treating every root as a primary resource — a flat collection with no {@code included}. */
    public static Object toJson(JsonLdDocument document) {
        List<String> rootIds = document.roots().stream().map(Node::id).toList();
        return toJson(document, rootIds);
    }

    /** Lowers to compact JSON:API text; {@code primaryIds} become {@code data}, the rest {@code included}. */
    public static String toText(JsonLdDocument document, Collection<String> primaryIds) {
        return Json.write(toJson(document, primaryIds));
    }

    /** Lowers to compact JSON:API text, every root primary. */
    public static String toText(JsonLdDocument document) {
        return Json.write(toJson(document));
    }

    /** Collects a node and, depth-first, any embedded descendants — deduplicated by id, in encounter order. */
    private void flatten(Node node) {
        if (typeById.containsKey(node.id())) {
            return;
        }
        typeById.put(node.id(), node.type());
        allNodes.add(node);
        for (Property property : node.properties()) {
            for (Value value : property.values()) {
                if (value instanceof Embedded embedded) {
                    flatten(embedded.node());
                }
            }
        }
    }

    private Map<String, Object> build(Set<String> primaryIds) {
        List<Object> data = new ArrayList<>();
        List<Object> included = new ArrayList<>();
        for (Node node : allNodes) {
            (primaryIds.contains(node.id()) ? data : included).add(resource(node));
        }
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("data", primaryIds.size() == 1 ? data.get(0) : data); // one primary -> object, else array
        if (!included.isEmpty()) {
            document.put("included", included);
        }
        return document;
    }

    private Map<String, Object> resource(Node node) {
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("type", node.type());
        String bareId = bareId(node.id(), node.type());
        if (bareId != null) {
            resource.put("id", bareId); // a blank/client-generated resource has no composed id -> no "id" member
        }
        Map<String, Object> attributes = new LinkedHashMap<>();
        Map<String, Object> relationships = new LinkedHashMap<>();
        for (Property property : node.properties()) {
            if (isRelationship(property)) {
                relationships.put(property.predicate(), relationship(property));
            } else {
                attributes.put(property.predicate(), attribute(property));
            }
        }
        if (!attributes.isEmpty()) {
            resource.put("attributes", attributes);
        }
        if (!relationships.isEmpty()) {
            resource.put("relationships", relationships);
        }
        return resource;
    }

    /** A property is a relationship when its values are references or embedded children, not datatype literals. */
    private static boolean isRelationship(Property property) {
        return !property.values().isEmpty() && !(property.values().get(0) instanceof Literal);
    }

    /** {@code attributes} value: a scalar, or a JSON array for an ordered or many-valued property. */
    private static Object attribute(Property property) {
        List<Value> values = property.values();
        if (!property.ordered() && values.size() == 1) {
            return ((Literal) values.get(0)).value();
        }
        List<Object> array = new ArrayList<>(values.size());
        for (Value value : values) {
            array.add(((Literal) value).value());
        }
        return array;
    }

    /** {@code relationships} value: {@code {"data": …}} — null for empty, a resource identifier for to-one, an array for to-many. */
    private Map<String, Object> relationship(Property property) {
        List<Value> values = property.values();
        Map<String, Object> linkage = new LinkedHashMap<>();
        if (values.isEmpty()) {
            linkage.put("data", null);
        } else if (values.size() == 1) {
            linkage.put("data", resourceIdentifier(values.get(0)));
        } else {
            List<Object> identifiers = new ArrayList<>(values.size());
            for (Value value : values) {
                identifiers.add(resourceIdentifier(value));
            }
            linkage.put("data", identifiers);
        }
        return linkage;
    }

    /** A {@code {type,id}} resource identifier for a reference or a (flattened) embedded child. */
    private Map<String, Object> resourceIdentifier(Value value) {
        String targetId = value instanceof Ref ref ? ref.id() : ((Embedded) value).node().id();
        String type = typeById.get(targetId);
        Map<String, Object> identifier = new LinkedHashMap<>();
        identifier.put("type", type);
        String bareId = bareId(targetId, type);
        identifier.put("id", bareId != null ? bareId : targetId); // fall back to the raw id for an un-composed target
        return identifier;
    }

    /** Strips the {@code type/} prefix from a composed identity; {@code null} when {@code id} is not so composed. */
    private static String bareId(String id, String type) {
        String prefix = type + "/";
        return type != null && id.startsWith(prefix) ? id.substring(prefix.length()) : null;
    }
}
