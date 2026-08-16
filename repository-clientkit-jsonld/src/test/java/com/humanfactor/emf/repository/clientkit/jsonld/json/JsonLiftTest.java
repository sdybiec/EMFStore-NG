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

/** Lifting plain JSON into a JsonLdDocument via a JsonBinding, and on to a Project (ADR 0009). */
class JsonLiftTest {

    private static final String SCHEMA = "http://example.org/library";

    private final JsonBinding binding = ExplicitBinding.builder(SCHEMA)
            .id("id").typeField("kind")
            .reference("authorId", "Person")
            .containment("chapters")
            .build();

    private final String book = """
            { "id": "urn:book:1", "kind": "Book",
              "title": "EMF",
              "keywords": ["ecore", "mof"],
              "authorId": "urn:person:1",
              "chapters": [ { "id": "urn:ch:1", "kind": "Chapter", "heading": "Intro" } ] }""";

    private static Property propNamed(Node node, String predicate) {
        return node.properties().stream().filter(p -> p.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    @Test
    void bindingSuppliesIdentityTypeAndTheAttributeReferenceContainmentSplit() {
        Node bookNode = JsonLift.fromText(book, binding).roots().get(0);

        assertEquals("urn:book:1", bookNode.id());   // the id field became identity
        assertEquals("Book", bookNode.type());        // the type field became @type

        assertEquals("EMF", ((Literal) propNamed(bookNode, "title").values().get(0)).value()); // plain attribute
        Property keywords = propNamed(bookNode, "keywords");
        assertTrue(keywords.ordered(), "a JSON array is an ordered property");
        assertEquals(List.of("ecore", "mof"), keywords.values().stream().map(v -> ((Literal) v).value()).toList());

        assertTrue(propNamed(bookNode, "authorId").values().get(0) instanceof Ref, "a declared ref field is a reference");
        assertEquals("urn:person:1", ((Ref) propNamed(bookNode, "authorId").values().get(0)).id());

        assertTrue(propNamed(bookNode, "chapters").values().get(0) instanceof Embedded, "a declared containment nests");
        assertEquals("urn:ch:1", ((Embedded) propNamed(bookNode, "chapters").values().get(0)).node().id());
    }

    @Test
    void liftedJsonProjectsToaProjectWithRealIdentityTypeAndReferences() {
        JsonLdDocument doc = JsonLift.fromText(book, binding);
        Project project = new JsonLdModelMapping(SCHEMA).toProject(doc);

        assertEquals("Book", project.element(ModelElementId.fromString("urn:book:1")).type());
        assertEquals("EMF", project.element(ModelElementId.fromString("urn:book:1")).getAttribute("title"));
        assertEquals(List.of(ModelElementId.fromString("urn:person:1")),
                project.element(ModelElementId.fromString("urn:book:1")).references("authorId"));
        assertEquals(List.of(ModelElementId.fromString("urn:ch:1")),
                project.element(ModelElementId.fromString("urn:book:1")).references("chapters")); // containment edge
        assertEquals("Chapter", project.element(ModelElementId.fromString("urn:ch:1")).type());
    }

    @Test
    void liftsaTopLevelArrayOfObjects() {
        String people = """
                [ { "id": "urn:p:1", "kind": "Person", "name": "Ada" },
                  { "id": "urn:p:2", "kind": "Person", "name": "Ed" } ]""";
        JsonBinding b = ExplicitBinding.builder(SCHEMA).id("id").typeField("kind").build();
        JsonLdDocument doc = JsonLift.fromText(people, b);
        assertEquals(2, doc.roots().size());
        assertEquals(List.of("urn:p:1", "urn:p:2"), doc.roots().stream().map(Node::id).toList());
    }

    @Test
    void assignsPositionalIdentityToanObjectWithNoIdField() {
        JsonBinding b = ExplicitBinding.builder(SCHEMA).typeConstant("Note").build();
        Node note = JsonLift.fromText("{ \"text\": \"anon\" }", b).roots().get(0);
        assertTrue(note.id().startsWith("_:"), "no id field -> positional (blank) identity, skolemized on mapping");
        assertEquals("Note", note.type(), "a constant type applies when no type field is present");
    }
}
