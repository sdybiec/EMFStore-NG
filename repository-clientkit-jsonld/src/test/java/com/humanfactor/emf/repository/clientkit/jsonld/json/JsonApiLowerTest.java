package com.humanfactor.emf.repository.clientkit.jsonld.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.transport.Json;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Reverse lowering: JsonLdDocument (and Project) → JSON:API compound document, and the full JSON:API round-trip (ADR 0009). */
class JsonApiLowerTest {

    private static final String SCHEMA = "http://example.org/library";
    private final JsonLdModelMapping mapper = new JsonLdModelMapping(SCHEMA);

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

    @Test
    void lowersaSingleResourceWithAttributesAndBothRelationshipArities() {
        JsonLdDocument doc = JsonApi.toDocument(ARTICLE, SCHEMA);
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) JsonApiLower.toJson(doc, List.of("articles/1"));

        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) out.get("data"); // one primary -> a single object, not an array
        assertEquals("articles", data.get("type"));
        assertEquals("1", data.get("id")); // composed id split back to the bare JSON:API id

        @SuppressWarnings("unchecked")
        Map<String, Object> attributes = (Map<String, Object>) data.get("attributes");
        assertEquals("JSON:API paints my bikeshed!", attributes.get("title")); // scalar attribute
        assertEquals(List.of("intro", "spec"), attributes.get("tags"));         // ordered/many-valued -> array

        @SuppressWarnings("unchecked")
        Map<String, Object> relationships = (Map<String, Object>) data.get("relationships");
        @SuppressWarnings("unchecked")
        Map<String, Object> author = (Map<String, Object>) relationships.get("author");
        assertEquals(Map.of("type", "people", "id", "9"), author.get("data")); // to-one -> object
        assertEquals(List.of(Map.of("type", "comments", "id", "5"), Map.of("type", "comments", "id", "12")),
                ((Map<?, ?>) relationships.get("comments")).get("data"));        // to-many -> array
    }

    @Test
    void roundTripsTheCompoundDocumentThroughtheProject() {
        JsonLdDocument lifted = JsonApi.toDocument(ARTICLE, SCHEMA);
        JsonLdDocument back = mapper.toModel(mapper.toProject(lifted));
        // JSON:API -> Project -> JSON:API reproduces the original, when the data node is named as the primary.
        assertEquals(Json.parse(ARTICLE), JsonApiLower.toJson(back, List.of("articles/1")));
    }

    @Test
    void treatsEveryRootAsPrimaryInTheConvenienceForm() {
        JsonLdDocument doc = JsonApi.toDocument("""
                { "data": [ { "type": "people", "id": "9", "attributes": { "name": "Dan" } },
                            { "type": "people", "id": "2", "attributes": { "name": "Ada" } } ] }""", SCHEMA);
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) JsonApiLower.toJson(doc);
        assertFalse(out.containsKey("included"), "a flat collection has no side-load");
        assertEquals(2, ((List<?>) out.get("data")).size()); // more than one primary -> an array
    }

    @Test
    void omitsTheIdForaClientGeneratedResource() {
        JsonLdDocument doc = JsonApi.toDocument("""
                { "data": { "type": "photos", "attributes": { "title": "Ember Hamster" } } }""", SCHEMA);
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) JsonApiLower.toJson(doc);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) out.get("data");
        assertEquals("photos", data.get("type"));
        assertFalse(data.containsKey("id"), "a resource with no composed id lowers without an id member");
    }

    @Test
    void toTextEmitsParseableJsonApi() {
        JsonLdDocument doc = JsonApi.toDocument(ARTICLE, SCHEMA);
        String text = JsonApiLower.toText(doc, List.of("articles/1"));
        assertTrue(Json.parse(text) instanceof Map, "lowered JSON:API text parses back to an object");
    }
}
