package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.transport.Json;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Reverse schema-driven lowering, and the plain-JSON round-trip a Rubric makes exact (ADR 0009). */
class RubricLowerTest {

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

    private static final String INSTANCE = """
            [ { "@id": "b1", "type": "Book", "title": "Analytical Engine", "author": "w1",
                "tags": ["engineering", "history"], "note": 7,
                "chapters": [ { "@id": "c1", "heading": "Intro" } ] },
              { "@id": "w1", "type": "Writer", "name": "Ada Lovelace" } ]""";

    @Test
    void lowersReferencesAsBareIdsAndOmitsSchemaImpliedChildTypes() {
        JsonLdDocument doc = RubricLift.toDocument(INSTANCE, RUBRIC);
        @SuppressWarnings("unchecked")
        List<Object> roots = (List<Object>) RubricLower.toJson(doc, RUBRIC);
        @SuppressWarnings("unchecked")
        Map<String, Object> book = (Map<String, Object>) roots.get(0);

        assertEquals("w1", book.get("author"));                  // cross-reference → bare foreign-key id, not {"$ref":…}
        assertEquals(List.of("engineering", "history"), book.get("tags"));

        @SuppressWarnings("unchecked")
        List<Object> chapters = (List<Object>) book.get("chapters"); // many → array even for one child
        @SuppressWarnings("unchecked")
        Map<String, Object> chapter = (Map<String, Object>) chapters.get(0);
        assertEquals("c1", chapter.get("@id"));
        assertInstanceOf(String.class, chapter.getOrDefault("heading", ""));
        assertEquals(null, chapter.get("type"), "the child's type is implied by the containment target — omitted");
    }

    @Test
    void roundTripsPlainJsonThroughLiftAndLower() {
        JsonLdDocument doc = RubricLift.toDocument(INSTANCE, RUBRIC);
        Object lowered = RubricLower.toJson(doc, RUBRIC);
        // lower(lift(json)) ≡ json — the foreign-key ref, unordered array, and untyped child all survive the trip.
        assertEquals(Json.parse(INSTANCE), lowered);
    }
}
