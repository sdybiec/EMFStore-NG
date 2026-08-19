package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature-map lifting: a Rubric {@code featureMap} feature lands as ordered {@link FeatureMapEntry}s on the Project. */
class RubricProjectLiftTest {

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/doc/1",
              "classes": {
                "Doc":       { "features": {
                  "body": { "ref": "Paragraph", "containment": true, "many": true } } },
                "Paragraph": { "features": {
                  "content": { "featureMap": {
                    "text":     { "attr": "string" },
                    "bold":     { "ref": "Bold",     "containment": true },
                    "emphasis": { "ref": "Emphasis", "containment": true },
                    "note":     { "any": "##local" } } } } },
                "Bold":      { "features": { "weight": { "attr": "int" } } },
                "Emphasis":  { "features": { "level":  { "attr": "int" } } },
                "Note":      { "features": { "msg":    { "attr": "string" } } } } }""");

    /** A document whose one paragraph mixes text runs, contained bold/emphasis elements, and an open-content note. */
    private static final String INSTANCE = """
            { "@id": "d1", "type": "Doc",
              "body": [
                { "@id": "p1", "type": "Paragraph",
                  "content": [
                    { "text": "The " },
                    { "bold": { "@id": "b1", "type": "Bold", "weight": 700 } },
                    { "text": " quick " },
                    { "emphasis": { "@id": "e1", "type": "Emphasis", "level": 2 } },
                    { "note": { "@id": "n1", "type": "Note", "msg": "aside" } },
                    { "text": " fox." } ] } ] }""";

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    @Test
    void liftsAnOrderedFeatureMapOntoTheOwnerElement() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);

        List<FeatureMapEntry> content = project.element(id("p1")).featureMap("content");
        assertEquals(6, content.size(), "one entry per array element, in order");

        // member name + value kind, in the exact interleaved order (that is the whole point of mixed content).
        assertEntry(content.get(0), "text", false, "The ");
        assertEntry(content.get(1), "bold", true, "b1");
        assertEntry(content.get(2), "text", false, " quick ");
        assertEntry(content.get(3), "emphasis", true, "e1");
        assertEntry(content.get(4), "note", true, "n1");     // wildcard member — open content is containment
        assertEntry(content.get(5), "text", false, " fox.");
    }

    @Test
    void graftsContainedAndWildcardChildrenAsFullElements() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);

        // containment/wildcard members contain their elements — lifted with their own type and features.
        assertEquals("Bold", project.element(id("b1")).type());
        assertEquals(700, ((Number) project.element(id("b1")).getAttribute("weight")).intValue());
        assertEquals("Emphasis", project.element(id("e1")).type());
        assertEquals(2, ((Number) project.element(id("e1")).getAttribute("level")).intValue());
        assertEquals("Note", project.element(id("n1")).type(), "open content carries its own type, resolved by the wildcard");
        assertEquals("aside", project.element(id("n1")).getAttribute("msg"));
    }

    @Test
    void leavesTheFeatureMapFeatureOffTheDocumentPathAndKeepsOrdinaryFeatures() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);

        // the ordinary containment reference still lifts through the document pipeline, unaffected.
        assertEquals(List.of(id("p1")), project.element(id("d1")).references("body"));
        assertEquals("Paragraph", project.element(id("p1")).type());

        // the feature-map feature is NOT fabricated as an attribute or reference on the owner — it lives only as entries.
        assertTrue(project.element(id("p1")).references("content").isEmpty(), "content is a feature map, not a reference");
        assertNull(project.element(id("p1")).getAttribute("content"), "content is a feature map, not an attribute");
    }

    private static void assertEntry(FeatureMapEntry entry, String member, boolean reference, String value) {
        assertEquals(member, entry.feature());
        assertEquals(reference, entry.isReference());
        if (reference) {
            assertEquals(id(value), entry.value().reference());
        } else {
            assertEquals(value, entry.value().datatype());
        }
    }
}
