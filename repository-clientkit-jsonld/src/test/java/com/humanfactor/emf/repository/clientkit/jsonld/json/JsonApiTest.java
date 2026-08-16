package com.humanfactor.emf.repository.clientkit.jsonld.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Lifting a JSON:API document into a JsonLdDocument (the fixed-profile binding source), and on to a Project (ADR 0009). */
class JsonApiTest {

    private static final String SCHEMA = "http://example.org/library";

    /** A single primary resource with attributes, a to-one and a to-many relationship, plus side-loaded {@code included}. */
    private static final String ARTICLE = """
            { "data": {
                "type": "articles",
                "id": "1",
                "attributes": { "title": "JSON:API paints my bikeshed!", "tags": ["intro", "spec"] },
                "relationships": {
                  "author":   { "data": { "type": "people", "id": "9" } },
                  "comments": { "data": [ { "type": "comments", "id": "5" },
                                          { "type": "comments", "id": "12" } ] } } },
              "included": [
                { "type": "people",   "id": "9",  "attributes": { "name": "Dan" } },
                { "type": "comments", "id": "5",  "attributes": { "body": "First!" } },
                { "type": "comments", "id": "12", "attributes": { "body": "I like XML better" } } ] }""";

    private static Node nodeWithId(JsonLdDocument doc, String id) {
        return doc.roots().stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow();
    }

    private static Property propNamed(Node node, String predicate) {
        return node.properties().stream().filter(p -> p.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    @Test
    void liftsTheProfileScaffoldingIntoIdentifiedNodes() {
        JsonLdDocument doc = JsonApi.toDocument(ARTICLE, SCHEMA);

        // data + included become nodes, each keyed by the composed type/id (globally unique across the document).
        assertEquals(List.of("articles/1", "people/9", "comments/5", "comments/12"),
                doc.roots().stream().map(Node::id).toList());

        Node article = nodeWithId(doc, "articles/1");
        assertEquals("articles", article.type());

        // attributes become datatype attributes; a scalar is single, a JSON array is an ordered property.
        assertEquals("JSON:API paints my bikeshed!", ((Literal) propNamed(article, "title").values().get(0)).value());
        Property tags = propNamed(article, "tags");
        assertTrue(tags.ordered(), "an attribute array is an ordered property");
        assertEquals(List.of("intro", "spec"), tags.values().stream().map(v -> ((Literal) v).value()).toList());

        // relationships become references, resolved to the composed id; JSON:API relationships are sets, not lists.
        Property author = propNamed(article, "author");
        assertFalse(author.ordered(), "a relationship is an unordered set");
        assertEquals("people/9", ((Ref) author.values().get(0)).id());
        assertEquals(List.of("comments/5", "comments/12"),
                propNamed(article, "comments").values().stream().map(v -> ((Ref) v).id()).toList());
    }

    @Test
    void projectsToaProjectWithRealIdentityTypeAndReferences() {
        Project project = new JsonLdModelMapping(SCHEMA).toProject(JsonApi.toDocument(ARTICLE, SCHEMA));

        assertEquals("articles", project.element(ModelElementId.fromString("articles/1")).type());
        assertEquals("JSON:API paints my bikeshed!",
                project.element(ModelElementId.fromString("articles/1")).getAttribute("title"));
        assertEquals(List.of(ModelElementId.fromString("people/9")),
                project.element(ModelElementId.fromString("articles/1")).references("author"));
        assertEquals(List.of(ModelElementId.fromString("comments/5"), ModelElementId.fromString("comments/12")),
                project.element(ModelElementId.fromString("articles/1")).references("comments"));

        // a side-loaded resource is a first-class element, referenced by the primary one.
        assertEquals("people", project.element(ModelElementId.fromString("people/9")).type());
        assertEquals("Dan", project.element(ModelElementId.fromString("people/9")).getAttribute("name"));
    }

    @Test
    void acceptsaTopLevelArrayOfPrimaryResources() {
        JsonLdDocument doc = JsonApi.toDocument("""
                { "data": [ { "type": "people", "id": "9", "attributes": { "name": "Dan" } },
                            { "type": "people", "id": "2", "attributes": { "name": "Ada" } } ] }""", SCHEMA);
        assertEquals(List.of("people/9", "people/2"), doc.roots().stream().map(Node::id).toList());
    }

    @Test
    void mintsaBlankIdentityForaClientGeneratedResource() {
        Node node = JsonApi.toDocument("""
                { "data": { "type": "photos", "attributes": { "title": "Ember Hamster" } } }""", SCHEMA)
                .roots().get(0);
        assertTrue(node.id().startsWith("_:"), "a resource with no id gets a blank id, skolemized on mapping");
        assertEquals("photos", node.type());
    }
}
