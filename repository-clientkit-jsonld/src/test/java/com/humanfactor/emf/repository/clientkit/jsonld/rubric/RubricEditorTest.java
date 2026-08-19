package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdEditor;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Fail-fast edit-time guards for Rubric-governed editing (ADR 0013's edit-time guards). */
class RubricEditorTest {

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "enums": { "Color": ["RED", "GREEN", "BLUE"] },
              "classes": {
                "Book": { "features": {
                  "title":   { "attr": "string", "required": true },
                  "color":   { "attr": "Color" },
                  "tags":    { "attr": "string", "bounds": [0, 2] },
                  "aliases": { "attr": "string", "unique": true, "bounds": [0, 3] },
                  "author":  { "ref": "Writer" },
                  "related": { "ref": "Book", "bounds": [0, 2] } } },
                "Writer": { "features": { "name": { "attr": "string" } } } } }""");

    private static final String INSTANCE = """
            [ { "@id": "b1", "type": "Book", "title": "t", "color": "RED" },
              { "@id": "w1", "type": "Writer", "name": "Ada" },
              { "@id": "b2", "type": "Book", "title": "u" },
              { "@id": "b3", "type": "Book", "title": "v" },
              { "@id": "b4", "type": "Book", "title": "w" } ]""";

    private static RubricEditor editor() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);
        return RubricEditor.over(RUBRIC, JsonLdEditor.over(new JsonLdModelMapping(RUBRIC.id()), project));
    }

    private static List<String> related(RubricEditor ed) {
        return ed.project().element(ModelElementId.fromString("b1")).references("related").stream()
                .map(ModelElementId::value).toList();
    }

    @Test
    void rejectsanAttributeValueOutsideAnEnum() {
        RubricEditor ed = editor();
        RubricEditException e = assertThrows(RubricEditException.class,
                () -> ed.setAttribute("b1", "color", "PURPLE"));
        assertEquals("enum-membership", e.violation().code());
        // a valid literal is accepted
        assertDoesNotThrow(() -> ed.setAttribute("b1", "color", "GREEN"));
        assertEquals("GREEN", ed.project().element(ModelElementId.fromString("b1")).getAttribute("color"));
    }

    @Test
    void rejectsanAddPastTheUpperBoundOnAMultiValuedAttribute() {
        RubricEditor ed = editor();
        ed.addToAttribute("b1", "tags", "x");
        ed.addToAttribute("b1", "tags", "y"); // upper is 2 — now full
        RubricEditException e = assertThrows(RubricEditException.class, () -> ed.addToAttribute("b1", "tags", "z"));
        assertEquals("multiplicity", e.violation().code());
    }

    @Test
    void rejectsaWronglyTypedOraDanglingReferenceTarget() {
        RubricEditor ed = editor();
        assertEquals("type-mismatch",
                assertThrows(RubricEditException.class, () -> ed.setReference("b1", "author", "b2")).violation().code());
        assertEquals("dangling-reference",
                assertThrows(RubricEditException.class, () -> ed.setReference("b1", "author", "ghost")).violation().code());
        // a Writer is a valid author
        assertDoesNotThrow(() -> ed.setReference("b1", "author", "w1"));
    }

    @Test
    void rejectsaReferenceAddPastTheUpperBoundButNormalizesaDuplicate() {
        RubricEditor ed = editor();
        ed.addReference("b1", "related", "b2");
        ed.addReference("b1", "related", "b2"); // duplicate — normalized away, not a violation
        assertEquals(List.of("b2"), related(ed), "the duplicate target was deduped, not added");

        ed.addReference("b1", "related", "b3"); // now [b2, b3] — at the upper bound of 2
        RubricEditException e = assertThrows(RubricEditException.class, () -> ed.addReference("b1", "related", "b4"));
        assertEquals("multiplicity", e.violation().code());
        assertEquals(List.of("b2", "b3"), related(ed), "the rejected add did not change the reference");
    }

    @Test
    void normalizesaDuplicateAddToaUniqueAttributeButNotToaBag() {
        RubricEditor ed = editor();
        ModelElementId b1 = ModelElementId.fromString("b1");

        // aliases is declared unique — a duplicate add is normalized away (a no-op), the attribute mirror of a unique
        // reference add; the second "a" does not appear and does not count toward the upper bound.
        ed.addToAttribute("b1", "aliases", "a");
        ed.addToAttribute("b1", "aliases", "a");
        assertEquals(List.of("a"), ed.project().element(b1).attributeValues("aliases"),
                "the duplicate value of a unique attribute was deduped, not added");

        // tags is a bag (not unique) — a duplicate accumulates.
        ed.addToAttribute("b1", "tags", "x");
        ed.addToAttribute("b1", "tags", "x");
        assertEquals(List.of("x", "x"), ed.project().element(b1).attributeValues("tags"),
                "a non-unique attribute keeps the duplicate");
    }

    @Test
    void passesThroughEditsToUndeclaredFeatures() {
        RubricEditor ed = editor();
        // 'note' is not a declared Book feature — unguarded, delegates to the neutral editor.
        assertDoesNotThrow(() -> ed.setAttribute("b1", "note", "PURPLE"));
        assertEquals("PURPLE", ed.project().element(ModelElementId.fromString("b1")).getAttribute("note"));
    }
}
