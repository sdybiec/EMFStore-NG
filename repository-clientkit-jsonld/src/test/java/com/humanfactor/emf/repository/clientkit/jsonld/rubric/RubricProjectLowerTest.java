package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.Json;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Reverse feature-map lowering, and the plain-JSON round-trip a Rubric makes exact — feature maps included (ADR 0009/0012). */
class RubricProjectLowerTest {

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

    // Canonical id-mode form: a named containment member implies its child's type (omitted); the open-content wildcard
    // child states its own type. The paragraph's type is implied by the `body` containment target, so it too is omitted.
    private static final String INSTANCE = """
            { "@id": "d1", "type": "Doc",
              "body": [
                { "@id": "p1",
                  "content": [
                    { "text": "The " },
                    { "bold": { "@id": "b1", "weight": 700 } },
                    { "text": " quick " },
                    { "emphasis": { "@id": "e1", "level": 2 } },
                    { "note": { "@id": "n1", "type": "Note", "msg": "aside" } },
                    { "text": " fox." } ] } ] }""";

    @Test
    void lowersTheFeatureMapAsAnOrderedArrayOfSingleKeyEntryObjects() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);
        @SuppressWarnings("unchecked")
        Map<String, Object> doc = (Map<String, Object>) RubricProjectLower.toJson(project, RUBRIC);
        @SuppressWarnings("unchecked")
        Map<String, Object> paragraph = (Map<String, Object>) ((List<Object>) doc.get("body")).get(0);

        @SuppressWarnings("unchecked")
        List<Object> content = (List<Object>) paragraph.get("content");
        assertEquals(6, content.size(), "one single-key object per entry, in order");

        assertEquals(Map.of("text", "The "), content.get(0));   // attr member → scalar
        assertEquals(" quick ", ((Map<?, ?>) content.get(2)).get("text"));

        @SuppressWarnings("unchecked")
        Map<String, Object> bold = (Map<String, Object>) ((Map<?, ?>) content.get(1)).get("bold");
        assertEquals("b1", bold.get("@id"));                    // containment member → inline nested object
        assertEquals(700, ((Number) bold.get("weight")).intValue());
        assertNull(bold.get("type"), "a named member implies the child's type — omitted");

        @SuppressWarnings("unchecked")
        Map<String, Object> note = (Map<String, Object>) ((Map<?, ?>) content.get(4)).get("note");
        assertEquals("Note", note.get("type"), "open content keeps its own type");
    }

    @Test
    void roundTripsPlainJsonWithFeatureMapsThroughLiftAndLower() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);
        Object lowered = RubricProjectLower.toJson(project, RUBRIC);
        // lower(lift(json)) ≡ json — the ordered mixed content, the inline contained children (type implied, so omitted),
        // and the open-content wildcard child (type kept) all survive the round trip.
        assertEquals(Json.parse(INSTANCE), lowered);
    }

    @Test
    void lowersToParseableText() {
        Project project = RubricProjectLift.toProject(INSTANCE, RUBRIC);
        assertInstanceOf(Map.class, Json.parse(RubricProjectLower.toText(project, RUBRIC)));
    }
}
