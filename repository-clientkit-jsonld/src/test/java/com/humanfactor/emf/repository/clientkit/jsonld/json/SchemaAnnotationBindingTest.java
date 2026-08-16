package com.humanfactor.emf.repository.clientkit.jsonld.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Deriving a JsonBinding from an {@code x-vellum-*}-annotated JSON Schema and lifting plain JSON with it (ADR 0009). */
class SchemaAnnotationBindingTest {

    // The schema names each field's role; the data below carries no @id/@type of its own.
    private static final String SCHEMA = """
            { "$id": "http://example.org/library",
              "type": "object",
              "properties": {
                "id":       { "type": "string", "x-vellum-id": true },
                "kind":     { "type": "string", "x-vellum-type": true },
                "title":    { "type": "string" },
                "keywords": { "type": "array", "items": { "type": "string" } },
                "authorId": { "type": "string", "x-vellum-ref": "Person" },
                "chapters": { "type": "array", "x-vellum-containment": true,
                              "items": { "type": "object", "properties": {
                                  "id":      { "type": "string", "x-vellum-id": true },
                                  "kind":    { "type": "string", "x-vellum-type": true },
                                  "heading": { "type": "string" } } } } } }""";

    private static final String BOOK = """
            { "id": "urn:book:1", "kind": "Book",
              "title": "EMF",
              "keywords": ["ecore", "mof"],
              "authorId": "urn:person:1",
              "chapters": [ { "id": "urn:ch:1", "kind": "Chapter", "heading": "Intro" } ] }""";

    private final JsonBinding binding = SchemaAnnotationBinding.fromText(SCHEMA);

    private static Property propNamed(Node node, String predicate) {
        return node.properties().stream().filter(p -> p.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    @Test
    void takesTheMetamodelIdFromtheSchemaId() {
        assertEquals("http://example.org/library", binding.metamodelId());
    }

    @Test
    void theAnnotationsSupplyIdentityTypeAndTheAttributeReferenceContainmentSplit() {
        Node book = JsonLift.fromText(BOOK, binding).roots().get(0);

        assertEquals("urn:book:1", book.id());   // x-vellum-id field became identity
        assertEquals("Book", book.type());         // x-vellum-type field became @type

        assertEquals("EMF", ((Literal) propNamed(book, "title").values().get(0)).value()); // un-annotated -> attribute
        Property keywords = propNamed(book, "keywords");
        assertTrue(keywords.ordered(), "a JSON array is an ordered property");
        assertEquals(List.of("ecore", "mof"), keywords.values().stream().map(v -> ((Literal) v).value()).toList());

        assertTrue(propNamed(book, "authorId").values().get(0) instanceof Ref, "x-vellum-ref field is a reference");
        assertEquals("urn:person:1", ((Ref) propNamed(book, "authorId").values().get(0)).id());

        assertTrue(propNamed(book, "chapters").values().get(0) instanceof Embedded, "x-vellum-containment nests");
        Node chapter = ((Embedded) propNamed(book, "chapters").values().get(0)).node();
        assertEquals("urn:ch:1", chapter.id());    // nested annotations are collected too
        assertEquals("Chapter", chapter.type());
    }

    @Test
    void liftedJsonProjectsToaProjectWithRealIdentityTypeAndReferences() {
        Project project = new JsonLdModelMapping(binding.metamodelId()).toProject(JsonLift.fromText(BOOK, binding));

        assertEquals("Book", project.element(ModelElementId.fromString("urn:book:1")).type());
        assertEquals("EMF", project.element(ModelElementId.fromString("urn:book:1")).getAttribute("title"));
        assertEquals(List.of(ModelElementId.fromString("urn:person:1")),
                project.element(ModelElementId.fromString("urn:book:1")).references("authorId"));
        assertEquals(List.of(ModelElementId.fromString("urn:ch:1")),
                project.element(ModelElementId.fromString("urn:book:1")).references("chapters"));
        assertEquals("Chapter", project.element(ModelElementId.fromString("urn:ch:1")).type());
    }

    @Test
    void aSchemaLevelStringTypeFixesaConstantTypeWhenNoDiscriminatorIsPresent() {
        JsonBinding notes = SchemaAnnotationBinding.fromText("""
                { "$id": "http://example.org/notes",
                  "x-vellum-type": "Note",
                  "properties": { "text": { "type": "string" } } }""");
        Node note = JsonLift.fromText("{ \"text\": \"hi\" }", notes).roots().get(0);
        assertEquals("Note", note.type(), "the schema-level constant type applies");
        assertTrue(note.id().startsWith("_:"), "no x-vellum-id field -> positional (blank) identity");
    }

    @Test
    void anUntypedRefKeywordStillMarksaReference() {
        JsonBinding b = SchemaAnnotationBinding.fromText("""
                { "$id": "http://example.org/x",
                  "properties": { "id":  { "type": "string", "x-vellum-id": true },
                                  "rel": { "type": "string", "x-vellum-ref": true } } }""");
        Node node = JsonLift.fromText("{ \"id\": \"a\", \"rel\": \"b\" }", b).roots().get(0);
        assertTrue(propNamed(node, "rel").values().get(0) instanceof Ref, "x-vellum-ref:true is an untyped reference");
    }

    @Test
    void fallsBackToanOverrideWhenTheSchemaHasNoId() {
        JsonBinding b = SchemaAnnotationBinding.of(
                com.humanfactor.emf.repository.transport.Json.parseObject(
                        "{ \"properties\": { \"n\": { \"type\": \"string\" } } }"),
                "urn:fallback");
        assertEquals("urn:fallback", b.metamodelId());
    }
}
