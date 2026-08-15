package com.humanfactor.emf.repository.clientkit.jsonld;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;

import java.util.List;
import org.junit.jupiter.api.Test;

/** JSON-text → {@link JsonLdDocument} expansion (ADR 0009), and its round-trip through {@link JsonLdModelMapping}. */
class JsonLdExpanderTest {

    private static final String SCHEMA = "http://example.org/schema";

    private static Property propNamed(Node node, String predicate) {
        return node.properties().stream().filter(p -> p.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    private final String compact = """
            { "@context": {
                "@vocab": "http://example.org/",
                "foaf": "http://xmlns.com/foaf/0.1/",
                "knows": { "@id": "http://example.org/knows", "@type": "@id" },
                "tags":  { "@container": "@list" },
                "age":   { "@type": "http://www.w3.org/2001/XMLSchema#integer" }
              },
              "@id": "urn:person:1",
              "@type": "Person",
              "foaf:name": "Ada",
              "age": "36",
              "knows": "urn:person:2",
              "tags": ["math", "logic"],
              "homepage": { "@id": "urn:site:1" },
              "label": { "@value": "Ada", "@language": "en" }
            }""";

    @Test
    void expandsTermsPrefixesCoercionsAndValueForms() {
        Node person = JsonLdExpander.expand(compact, SCHEMA).roots().get(0);

        assertEquals("urn:person:1", person.id());
        assertEquals("http://example.org/Person", person.type()); // @type via @vocab

        // foaf:name → prefix expansion; a plain string literal.
        Literal name = (Literal) propNamed(person, "http://xmlns.com/foaf/0.1/name").values().get(0);
        assertEquals("Ada", name.value());

        // age → @vocab predicate, coerced to the declared datatype.
        Literal age = (Literal) propNamed(person, "http://example.org/age").values().get(0);
        assertEquals("36", age.value());
        assertEquals("http://www.w3.org/2001/XMLSchema#integer", age.datatype());

        // knows → @type:@id, so the string is a reference, not a literal.
        Property knows = propNamed(person, "http://example.org/knows");
        assertTrue(knows.values().get(0) instanceof Ref);
        assertEquals("urn:person:2", ((Ref) knows.values().get(0)).id());

        // tags → @container:@list, ordered, two literals in order.
        Property tags = propNamed(person, "http://example.org/tags");
        assertTrue(tags.ordered());
        assertEquals(List.of("math", "logic"), tags.values().stream().map(v -> ((Literal) v).value()).toList());

        // homepage → a {"@id"} object is a bare reference.
        assertTrue(propNamed(person, "http://example.org/homepage").values().get(0) instanceof Ref);

        // label → a language-tagged value object.
        Literal label = (Literal) propNamed(person, "http://example.org/label").values().get(0);
        assertEquals("en", label.language());
    }

    @Test
    void expandedDocumentRoundTripsThroughTheMapper() {
        JsonLdModelMapping mapper = new JsonLdModelMapping(SCHEMA);
        JsonLdDocument doc = JsonLdExpander.expand(compact, SCHEMA);
        assertEquals(doc.canonical(), mapper.toModel(mapper.toProject(doc)).canonical());
    }

    @Test
    void expandsaGraphArrayAndEmbedsNestedNodes() {
        String graph = """
                { "@context": { "@vocab": "http://example.org/" },
                  "@graph": [
                    { "@id": "urn:lib:1", "@type": "Library",
                      "book": { "@id": "urn:book:1", "@type": "Book", "title": "EMF" } },
                    { "@id": "urn:person:1", "@type": "Person", "name": "Ada" }
                  ] }""";
        JsonLdDocument doc = JsonLdExpander.expand(graph, SCHEMA);
        assertEquals(2, doc.roots().size());
        Node library = doc.roots().stream().filter(n -> n.id().equals("urn:lib:1")).findFirst().orElseThrow();
        assertTrue(propNamed(library, "http://example.org/book").values().get(0) instanceof Embedded,
                "a nested node object is embedded (containment)");

        // And it maps cleanly.
        JsonLdModelMapping mapper = new JsonLdModelMapping(SCHEMA);
        assertEquals(doc.canonical(), mapper.toModel(mapper.toProject(doc)).canonical());
    }

    @Test
    void assignsaBlankIdToaNodeWithoutAnId() {
        String anon = """
                { "@context": { "@vocab": "http://example.org/" },
                  "@type": "Person", "name": "Anon" }""";
        Node node = JsonLdExpander.expand(anon, SCHEMA).roots().get(0);
        assertTrue(node.id().startsWith("_:"), "a node with no @id gets a blank label");
    }

    @Test
    void expandWithStringContextUsesItAsTheMetamodelId() {
        JsonLdDocument doc = JsonLdExpander.expand("{ \"@context\": \"http://example.org/ctx\", \"@id\": \"urn:x:1\" }");
        assertEquals("http://example.org/ctx", doc.contextId());
    }
}
