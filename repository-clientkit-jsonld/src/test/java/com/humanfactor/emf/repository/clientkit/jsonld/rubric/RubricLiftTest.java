package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Embedded;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Literal;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Node;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Property;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument.Ref;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.clientkit.jsonld.json.EmfJson;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Schema-driven lifting: a Rubric resolves feature kinds a raw instance leaves implicit (ADR 0009). */
class RubricLiftTest {

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "classes": {
                "Book": { "features": {
                  "title":    { "attr": "string" },
                  "author":   { "ref": "Writer" },
                  "tags":     { "attr": "string", "many": true, "ordered": false },
                  "chapters": { "ref": "Chapter", "containment": true, "many": true } } },
                "Writer":  { "features": { "name": { "attr": "string" } } },
                "Chapter": { "features": { "heading": { "attr": "string" } } } } }""");

    /** Plain business JSON: `author` is a bare foreign-key id, `tags` an array, the chapter has no `type`, `note` is undeclared. */
    private static final String INSTANCE = """
            [ { "@id": "b1", "type": "Book", "title": "Analytical Engine", "author": "w1",
                "tags": ["engineering", "history"], "note": 7,
                "chapters": [ { "@id": "c1", "heading": "Intro" } ] },
              { "@id": "w1", "type": "Writer", "name": "Ada Lovelace" } ]""";

    private static Node node(JsonLdDocument doc, String id) {
        return doc.roots().stream().filter(n -> n.id().equals(id)).findFirst().orElseThrow();
    }

    private static Property prop(Node node, String predicate) {
        return node.properties().stream().filter(p -> p.predicate().equals(predicate)).findFirst().orElseThrow();
    }

    @Test
    void resolvesReferencesOrderingChildTypesAndFallsBack() {
        JsonLdDocument doc = RubricLift.toDocument(INSTANCE, RUBRIC);
        Node book = node(doc, "b1");

        // win 1 — a bare foreign-key id under a `ref` feature is a reference, not a datatype attribute.
        assertEquals("w1", ((Ref) prop(book, "author").values().get(0)).id());

        // win 2 — a many feature declared ordered:false lifts to an unordered set, though the JSON is an array.
        Property tags = prop(book, "tags");
        assertFalse(tags.ordered(), "declared ordered:false → unordered");
        assertEquals(List.of("engineering", "history"), tags.values().stream().map(v -> ((Literal) v).value()).toList());

        // win 3 — a contained child with no `type` is typed from the containment target (Chapter).
        Property chapters = prop(book, "chapters");
        assertTrue(chapters.ordered(), "containment many, ordered by default");
        Node chapter = ((Embedded) chapters.values().get(0)).node();
        assertEquals("Chapter", chapter.type());

        // declared datatype attribute, and the undeclared `note` degrades to value-inspection (a literal).
        assertEquals("Analytical Engine", ((Literal) prop(book, "title").values().get(0)).value());
        assertEquals(7, ((Number) ((Literal) prop(book, "note").values().get(0)).value()).intValue());
    }

    @Test
    void projectsToaProjectWithResolvedReferencesAndSchemaTypedChildren() {
        Project project = new JsonLdModelMapping(RUBRIC.id()).toProject(RubricLift.toDocument(INSTANCE, RUBRIC));

        assertEquals(List.of(ModelElementId.fromString("w1")),
                project.element(ModelElementId.fromString("b1")).references("author"));
        assertEquals("Chapter", project.element(ModelElementId.fromString("c1")).type());
        assertEquals("Writer", project.element(ModelElementId.fromString("w1")).type());
    }

    @Test
    void valueInspectionAloneMissesThePlainJsonReference() {
        // Contrast: EmfJson (no Rubric) reads the bare "w1" as a datatype attribute, not a reference — the gap the
        // Rubric closes. A cross-reference written as a plain foreign key is invisible to value-inspection.
        JsonLdDocument inspected = EmfJson.toDocument(INSTANCE, RUBRIC.id());
        assertInstanceOf(Literal.class, prop(node(inspected, "b1"), "author").values().get(0));
    }
}
