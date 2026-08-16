package com.humanfactor.emf.repository.clientkit.jsonld.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.transport.Json;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** Reverse lowering: Project → JsonLdDocument → plain JSON, and the full JSON → Project → JSON round-trip (ADR 0009). */
class JsonLowerTest {

    private static final String SCHEMA = "http://example.org/library";
    private final JsonLdModelMapping mapper = new JsonLdModelMapping(SCHEMA);

    private final JsonBinding binding = ExplicitBinding.builder(SCHEMA)
            .id("id").typeField("kind")
            .reference("authorId", "Person")
            .containment("chapters")
            .build();

    /** JSON → lift → Project → toModel → lower → JSON must reproduce the original tree. */
    private void assertRoundTrips(String json, JsonBinding binding) {
        JsonLdDocument lifted = JsonLift.fromText(json, binding);
        JsonLdDocument back = mapper.toModel(mapper.toProject(lifted));
        assertEquals(Json.parse(json), JsonLower.toJson(back, binding), "JSON round-trips through the Project");
    }

    @Test
    void roundTripsanObjectWithAttributesReferenceAndContainment() {
        assertRoundTrips("""
                { "id": "urn:book:1", "kind": "Book",
                  "title": "EMF",
                  "pages": 320,
                  "keywords": ["ecore", "mof"],
                  "authorId": "urn:person:1",
                  "chapters": [ { "id": "urn:ch:1", "kind": "Chapter", "heading": "Intro" } ] }""", binding);
    }

    @Test
    void roundTripsaTopLevelArray() {
        JsonBinding people = ExplicitBinding.builder(SCHEMA).id("id").typeField("kind").build();
        assertRoundTrips("""
                [ { "id": "urn:p:1", "kind": "Person", "name": "Ada" },
                  { "id": "urn:p:2", "kind": "Person", "name": "Ed" } ]""", people);
    }

    @Test
    void lowersIdentityAndTypeBackIntoTheBoundFields() {
        JsonLdDocument doc = JsonLift.fromText("{ \"id\": \"urn:x:1\", \"kind\": \"Note\", \"text\": \"hi\" }", binding);
        @SuppressWarnings("unchecked")
        Map<String, Object> json = (Map<String, Object>) JsonLower.toJson(mapper.toModel(mapper.toProject(doc)), binding);
        assertEquals("urn:x:1", json.get("id"));   // identity written back into the id field
        assertEquals("Note", json.get("kind"));     // type written back into the type field
        assertEquals("hi", json.get("text"));
    }

    @Test
    void toTextEmitsParseableJson() {
        JsonLdDocument doc = JsonLift.fromText("{ \"id\": \"urn:x:1\", \"kind\": \"Note\" }", binding);
        String text = JsonLower.toText(mapper.toModel(mapper.toProject(doc)), binding);
        assertTrue(Json.parse(text) instanceof Map, "lowered text parses back to a JSON object");
    }
}
