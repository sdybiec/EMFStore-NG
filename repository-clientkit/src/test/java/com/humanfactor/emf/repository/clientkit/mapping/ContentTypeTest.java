package com.humanfactor.emf.repository.clientkit.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Round-trip and canonicalization conformance for the metamodel-neutral {@link ContentType} (ADR 0014, phase 1). */
class ContentTypeTest {

    private static final String NS = "http://example.org/library/1.0";

    /** format is the inverse of parse for every family shape. */
    @Test
    void formatParseRoundTrip() {
        for (ContentType ct : new ContentType[] {
                ContentType.of("emf", NS),
                ContentType.of("cambium", NS, Map.of("pkg", "com.acme.library", "v", "2.43", "upgrades", "true")),
                ContentType.of("rubric", "acme/order", Map.of("v", "3")),
                ContentType.of("emfjson", "note") }) {
            assertEquals(ct, ContentType.parse(ct.format()), "parse∘format must be identity for " + ct.format());
        }
    }

    /** A parsed string re-formats identically (canonical), and params are ordered by key regardless of input order. */
    @Test
    void canonicalFormatIsOrderIndependent() {
        ContentType a = ContentType.parse("cambium:" + NS + "; v=2.43; pkg=com.acme; upgrades=true");
        ContentType b = ContentType.parse("cambium:" + NS + "; pkg=com.acme; upgrades=true; v=2.43");
        assertEquals(a, b, "param order must not affect equality");
        assertEquals(a.format(), b.format(), "canonical format must be identical");
        assertEquals("cambium:" + NS + "; pkg=com.acme; upgrades=true; v=2.43", a.format(),
                "params must be emitted in ascending key order");
    }

    /** EMF is the natural scheme; identifier is the nsURI and params are reachable. */
    @Test
    void fieldsAndParams() {
        ContentType ct = ContentType.parse("cambium:" + NS + "; pkg=com.acme.library; v=2.43");
        assertEquals("cambium", ct.scheme());
        assertEquals(NS, ct.identifier());
        assertEquals("2.43", ct.param("v").orElseThrow());
        assertEquals("com.acme.library", ct.param("pkg").orElseThrow());
        assertTrue(ct.param("absent").isEmpty());
    }

    /** A bare/legacy EMF nsURI (no scheme) is carried forward as scheme "emf" — the ADR 0008 → 0014 bridge. */
    @Test
    void legacyBareNsUriBecomesEmf() {
        for (String legacy : new String[] {NS, "https://example.org/x", "platform:/resource/p/model.ecore"}) {
            ContentType ct = ContentType.parse(legacy);
            assertEquals(ContentType.SCHEME_EMF, ct.scheme(), "legacy nsURI must parse as emf: " + legacy);
            assertEquals(legacy, ct.identifier());
            // Upgrades to the canonical "emf:<nsUri>" form, which then round-trips.
            assertEquals("emf:" + legacy, ct.format());
            assertEquals(ct, ContentType.parse(ct.format()));
        }
    }

    /** An "emf:" prefix on an http nsURI is a real scheme, not mistaken for the legacy path. */
    @Test
    void schemedHttpIdentifierIsNotTreatedAsLegacy() {
        ContentType ct = ContentType.parse("emf:" + NS);
        assertEquals("emf", ct.scheme());
        assertEquals(NS, ct.identifier());
    }

    /** Two content-types differing only by a parameter are distinct (the Cambium version case). */
    @Test
    void versionParameterDistinguishes() {
        ContentType v243 = ContentType.of("cambium", NS, Map.of("v", "2.43"));
        ContentType v244 = ContentType.of("cambium", NS, Map.of("v", "2.44"));
        assertNotEquals(v243, v244);
    }

    /** Constructor validation rejects malformed schemes, blank identifiers, and unsafe parameter content. */
    @Test
    void validationRejectsMalformedInput() {
        assertThrows(IllegalArgumentException.class, () -> ContentType.of("EMF", NS), "scheme must be lowercase token");
        assertThrows(IllegalArgumentException.class, () -> ContentType.of("emf", "  "), "identifier must be non-blank");
        Map<String, String> badKey = Map.of("Pkg", "x");
        assertThrows(IllegalArgumentException.class, () -> ContentType.of("cambium", NS, badKey), "param key token");
        Map<String, String> badValue = new LinkedHashMap<>();
        badValue.put("v", "2;43");
        assertThrows(IllegalArgumentException.class, () -> ContentType.of("cambium", NS, badValue), "value has ';'");
        assertThrows(IllegalArgumentException.class, () -> ContentType.parse("cambium:" + NS + "; brokenparam"),
                "parameter without '=' is malformed");
    }
}
