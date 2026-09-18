package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.transport.Json;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Pins the Rubric grammar's two statements of itself to each other.</b>
 *
 * <p>The grammar exists twice: declaratively as {@code docs/design/rubric.schema.json}, and imperatively inside
 * {@link RubricParser}, which enforces the same structural rules in Java. Until this test, <em>nothing asserted
 * the two agreed</em> — the meta-schema was referenced only from javadoc and loaded by no code, so a rule
 * tightened in the parser and not in the schema (or the reverse) was invisible until somebody hand-validated a
 * document with an external tool. The design note called that out as the gap; this closes it.
 *
 * <p>The pin is a <b>correspondence</b>, not a one-way check. For every document below the test asserts that
 * schema and parser reach the <em>same verdict</em>:
 *
 * <ul>
 *   <li>a document the parser accepts must validate against the meta-schema — otherwise the schema forbids
 *       something the grammar actually allows;</li>
 *   <li>a document the parser rejects <em>for a structural reason</em> must fail the meta-schema — otherwise the
 *       schema permits something the grammar does not.</li>
 * </ul>
 *
 * <p><b>Semantic rejections are deliberately excluded</b> from the second class. The schema says so itself: it
 * "validates STRUCTURE only; referential and semantic rules (a typeRef names a declared type, no inheritance
 * cycle, bounds lower&lt;=upper …) are checked by the loader, not by this schema." Asserting that the schema
 * catches an unresolved type reference would be asserting a rule it explicitly disclaims — so those cases are
 * listed separately and pinned the other way: parser rejects, schema accepts, <em>by design</em>. That split is
 * itself a claim worth pinning, because it is where the two definitions are meant to differ.
 *
 * <p>The meta-schema is read from the test classpath, placed there by a {@code testResource} mapping over
 * {@code docs/design} rather than copied into this module — one file, one truth. A second copy would reintroduce
 * exactly the drift this test exists to catch.
 */
@Tag("docs")
class RubricSchemaConformanceTest {

    private static final Map<String, Object> SCHEMA_DOC = load("/rubric.schema.json");
    private static final MiniJsonSchema SCHEMA = new MiniJsonSchema(SCHEMA_DOC);

    /** The parser's own headline fixture — the ExtendedLibrary Rubric, exercising most of the grammar. */
    private static final String EXTLIBRARY = """
            {
              "$grammar": "vellum/rubric/1",
              "id": "https://example.org/metamodels/extlibrary/1.0",
              "name": "extlibrary",
              "datatypes": { "ISBN": { "base": "string", "pattern": "^97[89]-\\\\d{10}$" } },
              "enums": { "BookCategory": ["Mystery", "ScienceFiction", "Biography"] },
              "classes": {
                "NamedElement": { "abstract": true, "features": { "name": { "attr": "string", "required": true } } },
                "Library": {
                  "superTypes": ["NamedElement"],
                  "features": {
                    "books":   { "ref": "Book",   "containment": true, "many": true, "conflict": "keyed:isbn" },
                    "writers": { "ref": "Writer", "containment": true, "many": true } } },
                "Book": {
                  "id": "isbn",
                  "superTypes": ["NamedElement"],
                  "features": {
                    "isbn":     { "attr": "ISBN", "required": true },
                    "pages":    { "attr": "int", "default": 0 },
                    "category": { "attr": "BookCategory" },
                    "tags":     { "attr": "string", "many": true, "ordered": false },
                    "author":   { "ref": "Writer", "opposite": "authored" } } },
                "Writer": {
                  "superTypes": ["NamedElement"],
                  "features": { "authored": { "ref": "Book", "many": true, "opposite": "author" } } }
              }
            }""";

    /** The grammar's corners the headline fixture does not reach: feature maps, bounds, the object enum form. */
    private static final String BREADTH = """
            {
              "$grammar": "vellum/rubric/1",
              "id": "urn:vellum:test:breadth",
              "enums": { "Priority": { "LOW": 1, "HIGH": 9 } },
              "datatypes": { "Code": { "base": "string", "format": "code" } },
              "classes": {
                "Doc": {
                  "features": {
                    "title":   { "attr": "string", "bounds": [1, 1] },
                    "authors": { "attr": "string", "many": true, "bounds": [0, "*"], "conflict": "unordered" },
                    "rank":    { "attr": "Priority" },
                    "body":    { "featureMap": {
                                   "text":  { "attr": "string" },
                                   "child": { "ref": "Doc", "containment": true },
                                   "other": { "any": "##other" } } } } } }
            }""";

    // ---- the correspondence ---------------------------------------------------------------------------------

    @Test
    void documentsTheParserAcceptsAlsoValidateAgainstTheMetaSchema() {
        for (String document : List.of(EXTLIBRARY, BREADTH)) {
            RubricParser.parse(document); // the parser's verdict: accepted
            assertEquals(List.of(), violations(document),
                    "the parser accepts this Rubric but the meta-schema rejects it — the schema forbids "
                    + "something the grammar allows");
        }
    }

    /**
     * <b>The correspondence above is only as wide as its fixtures, and that is how a key went missing.</b>
     *
     * <p>{@link #documentsTheParserAcceptsAlsoValidateAgainstTheMetaSchema} walks two documents. It can only
     * compare the keys those documents happen to use — so {@code unique}, which
     * {@link RubricParser} accepted and the meta-schema's {@code attribute} definition omitted under
     * {@code additionalProperties: false}, was invisible: neither fixture declared it. A document using it
     * parsed cleanly and failed its own grammar's schema, and nothing here noticed.
     *
     * <p>Adding a third fixture would have fixed that one key and left the next one exposed. Asking whether each
     * <em>present</em> key agrees cannot find an <em>absent</em> one, so this enumerates both definitions and
     * compares them as sets. It is fixture-independent by construction: a key added to either side without the
     * other fails here on the next run, whatever it is called.
     */
    @Test
    void everyKeyTheParserAcceptsIsDeclaredByTheMetaSchemaAndViceVersa() {
        assertKeysAgree("the document root", RubricParser.TOP_KEYS, properties(SCHEMA_DOC));
        assertKeysAgree("datatype", RubricParser.DATATYPE_KEYS, definition("datatype"));
        assertKeysAgree("class", RubricParser.CLASS_KEYS, definition("class"));
        assertKeysAgree("attribute", RubricParser.ATTRIBUTE_KEYS, definition("attribute"));
        assertKeysAgree("reference", RubricParser.REFERENCE_KEYS, definition("reference"));
        assertKeysAgree("featureMap", RubricParser.FEATURE_MAP_KEYS, definition("featureMap"));
    }

    private static void assertKeysAgree(String what, Set<String> parserKeys, Set<String> schemaKeys) {
        assertEquals(new TreeSet<>(parserKeys), new TreeSet<>(schemaKeys),
                "the parser and the meta-schema disagree about which keys a " + what + " may carry. A key the "
                + "parser accepts and the schema omits makes a valid Rubric fail its own grammar; a key the "
                + "schema declares and the parser rejects does the reverse.");
    }

    @SuppressWarnings("unchecked")
    private static Set<String> definition(String name) {
        Map<String, Object> defs = (Map<String, Object>) SCHEMA_DOC.get("$defs");
        return properties((Map<String, Object>) defs.get(name));
    }

    @SuppressWarnings("unchecked")
    private static Set<String> properties(Map<String, Object> schemaObject) {
        Object props = schemaObject.get("properties");
        assertTrue(props instanceof Map, "expected a `properties` map, found " + props);
        return ((Map<String, Object>) props).keySet();
    }

    @Test
    void documentsTheParserRejectsStructurallyAlsoFailTheMetaSchema() {
        assertBothReject("wrong $grammar constant", """
                { "$grammar": "vellum/ecore-lite/1", "id": "x", "classes": {} }""");
        assertBothReject("unknown top-level key", """
                { "$grammar": "vellum/rubric/1", "id": "x", "classes": {}, "bogus": 1 }""");
        assertBothReject("missing required classes", """
                { "$grammar": "vellum/rubric/1", "id": "x" }""");
        assertBothReject("feature declaring neither attr nor ref nor featureMap", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "f": { "many": true } } } } }""");
        assertBothReject("feature declaring both attr and ref", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "f": { "attr": "string", "ref": "A" } } } } }""");
        assertBothReject("identifier with an illegal character", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "Not-A-Name": { "features": {} } } }""");
        assertBothReject("unknown built-in datatype base", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "datatypes": { "D": { "base": "uint128" } }, "classes": {} }""");
        assertBothReject("conflict policy outside the pinned vocabulary", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "f": { "attr": "string", "conflict": "whenever" } } } } }""");
        assertBothReject("empty enum array", """
                { "$grammar": "vellum/rubric/1", "id": "x", "enums": { "E": [] }, "classes": {} }""");
        assertBothReject("wildcard outside the closed set", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "m": { "featureMap": { "k": { "any": "##whatever" } } } } } } }""");
    }

    /**
     * The other half of the pin: rules the parser enforces and the meta-schema deliberately does <b>not</b>.
     * If a future schema revision started catching these, this test would fail — which is the point. The split
     * between structural and semantic is a design decision, and it should not drift silently either.
     */
    @Test
    void semanticRulesAreTheParsersAloneAndTheSchemaSaysSo() {
        assertParserOnlyRejects("a typeRef naming no declared type", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "f": { "ref": "Nonexistent" } } } } }""");
        assertParserOnlyRejects("an inheritance cycle", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "superTypes": ["B"] }, "B": { "superTypes": ["A"] } } }""");
        // The three list modifiers on a single-valued feature. Each once validated, parsed, and was silently
        // discarded — RubricConflictPolicy starts `if (!many) return;`, and RubricEditor reads `unique` only on
        // the many-valued add path. Expressing "only when many" in JSON Schema needs conditional keywords the
        // meta-schema stays clear of, so these are the loader's rules — pinned here as such.
        assertParserOnlyRejects("a conflict policy on a single-valued feature", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "f": { "attr": "int", "conflict": "unordered" } } } } }""");
        assertParserOnlyRejects("unique on a single-valued attribute", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "f": { "attr": "int", "unique": true } } } } }""");
        assertParserOnlyRejects("ordered on a single-valued feature", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "f": { "attr": "int", "ordered": false } } } } }""");
    }

    // ---- the validator's own fault injection ------------------------------------------------------------------

    /**
     * A hand-rolled validator that under-checks would make every assertion above vacuous, so each keyword the
     * meta-schema leans on is demonstrated <em>rejecting</em> here. This is the same discipline the rest of this
     * repo applies to any guard: watch it fail before believing it.
     */
    @Test
    void everyKeywordTheMetaSchemaUsesIsDemonstrablyEnforced() {
        MiniJsonSchema type = schema("{ \"type\": \"string\" }");
        assertFalse(type.validate(1L).isEmpty(), "type");
        assertTrue(type.validate("ok").isEmpty(), "type accepts a match");

        assertFalse(schema("{ \"const\": \"a\" }").validate("b").isEmpty(), "const");
        assertFalse(schema("{ \"enum\": [\"a\", \"b\"] }").validate("c").isEmpty(), "enum");
        assertFalse(schema("{ \"pattern\": \"^[a-z]+$\" }").validate("A1").isEmpty(), "pattern");
        assertFalse(schema("{ \"minLength\": 2 }").validate("a").isEmpty(), "minLength");
        assertFalse(schema("{ \"minimum\": 1 }").validate(0L).isEmpty(), "minimum");

        assertFalse(objectSchema("{ \"required\": [\"a\"] }", "{}").isEmpty(), "required");
        assertFalse(objectSchema("{ \"minProperties\": 1 }", "{}").isEmpty(), "minProperties");
        assertFalse(objectSchema("{ \"additionalProperties\": false }", "{\"x\": 1}").isEmpty(),
                "additionalProperties:false");
        assertFalse(objectSchema("{ \"properties\": { \"a\": { \"type\": \"string\" } } }", "{\"a\": 1}").isEmpty(),
                "properties");
        assertFalse(objectSchema("{ \"propertyNames\": { \"pattern\": \"^[a-z]+$\" } }", "{\"A\": 1}").isEmpty(),
                "propertyNames");
        assertFalse(objectSchema("{ \"additionalProperties\": { \"type\": \"string\" } }", "{\"a\": 1}").isEmpty(),
                "additionalProperties as a schema");

        assertFalse(arraySchema("{ \"minItems\": 2 }", "[1]").isEmpty(), "minItems");
        assertFalse(arraySchema("{ \"maxItems\": 1 }", "[1, 2]").isEmpty(), "maxItems");
        assertFalse(arraySchema("{ \"uniqueItems\": true }", "[1, 1]").isEmpty(), "uniqueItems");
        assertFalse(arraySchema("{ \"items\": { \"type\": \"string\" } }", "[1]").isEmpty(), "items");
        assertFalse(arraySchema("{ \"prefixItems\": [ { \"type\": \"string\" } ] }", "[1]").isEmpty(), "prefixItems");
        assertFalse(arraySchema("{ \"prefixItems\": [ { \"type\": \"integer\" } ], \"items\": false }", "[1, 2]")
                .isEmpty(), "items:false caps a tuple");

        assertFalse(schema("{ \"oneOf\": [ { \"type\": \"string\" }, { \"type\": \"integer\" } ] }")
                .validate(true).isEmpty(), "oneOf with no match");
        assertFalse(schema("{ \"oneOf\": [ { \"minLength\": 1 }, { \"pattern\": \"a\" } ] }")
                .validate("a").isEmpty(), "oneOf matching two branches");

        assertFalse(schema("false").validate("anything").isEmpty(), "the false schema");
        assertTrue(schema("true").validate("anything").isEmpty(), "the true schema");
    }

    /** The validator must refuse to silently ignore a keyword it cannot enforce. */
    @Test
    void anUnimplementedKeywordFailsLoudlyRatherThanPassing() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> schema("{ \"allOf\": [ { \"type\": \"string\" } ] }").validate("x"));
        assertTrue(thrown.getMessage().contains("allOf"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("does not implement"), thrown.getMessage());
    }

    /** And the meta-schema on disk must stay inside the subset the validator actually enforces. */
    @Test
    void theMetaSchemaUsesOnlyKeywordsThisValidatorEnforces() {
        assertEquals(List.of(), violations(EXTLIBRARY),
                "walking a full document touches every branch of the meta-schema; an unimplemented keyword "
                + "would have thrown rather than returned violations");
    }

    // ---- harness --------------------------------------------------------------------------------------------

    private static void assertBothReject(String why, String document) {
        assertThrows(RubricException.class, () -> RubricParser.parse(document),
                "the parser should reject: " + why);
        assertFalse(violations(document).isEmpty(),
                "the meta-schema should reject (" + why + ") — the parser does, so the schema permits "
                + "something the grammar forbids");
    }

    private static void assertParserOnlyRejects(String why, String document) {
        assertThrows(RubricException.class, () -> RubricParser.parse(document),
                "the parser should reject: " + why);
        assertEquals(List.of(), violations(document),
                "the meta-schema disclaims semantic rules, so it should still accept (" + why + "); if it now "
                + "catches this, the structural/semantic split has moved and both sides need re-stating");
    }

    private static List<String> violations(String document) {
        return SCHEMA.validate(Json.parse(document));
    }

    private static MiniJsonSchema schema(String json) {
        Object parsed = Json.parse(json);
        return new MiniJsonSchema(parsed instanceof Map
                ? Json.parseObject(json)
                : Map.of("oneOf", List.of(parsed))); // boolean schemas: wrap so the root is a map
    }

    private static List<String> objectSchema(String schemaJson, String instanceJson) {
        return new MiniJsonSchema(Json.parseObject(schemaJson)).validate(Json.parse(instanceJson));
    }

    private static List<String> arraySchema(String schemaJson, String instanceJson) {
        return new MiniJsonSchema(Json.parseObject(schemaJson)).validate(Json.parse(instanceJson));
    }

    private static Map<String, Object> load(String resource) {
        try (InputStream in = RubricSchemaConformanceTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(
                        resource + " is not on the test classpath — the pom's testResource mapping over "
                        + "docs/design is what puts it there");
            }
            return Json.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + resource, e);
        }
    }
}
