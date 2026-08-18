package com.humanfactor.emf.repository.clientkit.jsonld.json;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.transport.Json;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Reverse lowering: JsonLdDocument → emfjson document, and the full emfjson round-trip (ADR 0009). */
class EmfJsonLowerTest {

    private static final String MM = "https://example.org/metamodels/extlibrary/1.0";

    private static final String LIBRARY = """
            { "@id": "lib", "type": "Library", "name": "City Library",
              "books": [
                { "@id": "b1", "type": "Book", "title": "Analytical Engine",
                  "tags": ["engineering", "history"], "author": { "$ref": "w1" } },
                { "@id": "b2", "type": "Book", "title": "Notes" } ],
              "writers": [ { "@id": "w1", "type": "Writer", "fullName": "Ada Lovelace" } ] }""";

    @Test
    void lowersTheContainmentTreeNestedWithRefsAndScalars() {
        JsonLdDocument doc = EmfJson.toDocument(LIBRARY, MM);
        @SuppressWarnings("unchecked")
        Map<String, Object> lib = (Map<String, Object>) EmfJsonLower.toJson(doc);

        assertEquals("lib", lib.get("@id"));
        assertEquals("Library", lib.get("type"));
        assertEquals("City Library", lib.get("name"));            // single unordered attribute → scalar

        // containment stays nested; the array preserves order.
        @SuppressWarnings("unchecked")
        List<Object> books = (List<Object>) lib.get("books");
        @SuppressWarnings("unchecked")
        Map<String, Object> b1 = (Map<String, Object>) books.get(0);
        assertEquals("b1", b1.get("@id"));
        assertEquals(List.of("engineering", "history"), b1.get("tags")); // ordered attribute → array
        assertEquals(Map.of("$ref", "w1"), b1.get("author"));            // cross-reference → {"$ref": id}
    }

    @Test
    void roundTripsAnIdModeEmfjsonDocument() {
        JsonLdDocument doc = EmfJson.toDocument(LIBRARY, MM);
        Object lowered = EmfJsonLower.toJson(doc);
        // lower(lift(json)) ≡ json — compared as parsed trees (map equality is order-insensitive; arrays keep order).
        assertEquals(Json.parse(LIBRARY), lowered);
    }
}
