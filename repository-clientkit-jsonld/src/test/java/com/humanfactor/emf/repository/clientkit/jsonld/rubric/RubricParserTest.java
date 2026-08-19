package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Attribute;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;

import org.junit.jupiter.api.Test;

/** Parsing and resolving a Rubric metamodel — the ExtendedLibrary example, and the structural/semantic rejections. */
class RubricParserTest {

    /** The ExtendedLibrary Rubric: abstract supertype, containment, a keyed feature, an unordered attribute, an opposite pair. */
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

    static Rubric extlibrary() {
        return RubricParser.parse(EXTLIBRARY);
    }

    @Test
    void parsesTheDocumentDatatypesEnumsAndClasses() {
        Rubric r = extlibrary();
        assertEquals("https://example.org/metamodels/extlibrary/1.0", r.id());
        assertEquals("extlibrary", r.name());
        assertEquals("string", r.datatypes().get("ISBN").base());
        assertEquals(3, r.enums().get("BookCategory").literals().size());
        assertEquals(java.util.Set.of("NamedElement", "Library", "Book", "Writer"), r.classes().keySet());
    }

    @Test
    void resolvesFeatureKindsAndModifiers() {
        Rubric r = extlibrary();

        Attribute pages = assertInstanceOf(Attribute.class, r.feature("Book", "pages").orElseThrow());
        assertEquals("int", pages.type());
        assertFalse(pages.many());
        assertEquals(0, ((Number) pages.defaultValue()).intValue());

        Attribute tags = assertInstanceOf(Attribute.class, r.feature("Book", "tags").orElseThrow());
        assertTrue(tags.many());
        assertFalse(tags.ordered(), "declared ordered:false");
        assertFalse(tags.unique(), "an attribute defaults to a bag (unique:false) unless declared unique");

        Reference books = assertInstanceOf(Reference.class, r.feature("Library", "books").orElseThrow());
        assertTrue(books.containment());
        assertTrue(books.many());
        assertEquals("keyed:isbn", books.conflict());

        Reference author = assertInstanceOf(Reference.class, r.feature("Book", "author").orElseThrow());
        assertEquals("Writer", author.type());
        assertEquals("authored", author.opposite());
    }

    @Test
    void parsesTheUniqueAttributeModifier() {
        Rubric r = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/u/1",
                  "classes": { "Book": { "features": {
                    "aliases": { "attr": "string", "unique": true, "bounds": [0, 5] },
                    "notes":   { "attr": "string", "many": true } } } } }""");

        Attribute aliases = assertInstanceOf(Attribute.class, r.feature("Book", "aliases").orElseThrow());
        assertTrue(aliases.unique(), "declared unique:true — a set");
        Attribute notes = assertInstanceOf(Attribute.class, r.feature("Book", "notes").orElseThrow());
        assertFalse(notes.unique(), "no unique declaration — a bag");
    }

    @Test
    void resolvesInheritedFeaturesConcretenessAndIdentity() {
        Rubric r = extlibrary();

        // `name` is declared on the abstract NamedElement and inherited by Book.
        Attribute name = assertInstanceOf(Attribute.class, r.feature("Book", "name").orElseThrow());
        assertTrue(name.required());
        assertTrue(r.effectiveFeatures("Book").stream().anyMatch(f -> f.name().equals("name")), "inherited");
        assertEquals(6, r.effectiveFeatures("Book").size()); // name + isbn/pages/category/tags/author

        assertFalse(r.isConcrete("NamedElement"), "abstract");
        assertTrue(r.isConcrete("Book"));

        assertEquals("isbn", r.classes().get("Book").idFeature());
    }

    // --- structural + semantic rejections ------------------------------------------------------------------------

    private static void rejects(String why, String json) {
        assertThrows(RubricException.class, () -> RubricParser.parse(json), why);
    }

    @Test
    void rejectsMalformedDocuments() {
        rejects("wrong $grammar", """
                { "$grammar": "vellum/ecore-lite/1", "id": "x", "classes": {} }""");
        rejects("unknown top-level key", """
                { "$grammar": "vellum/rubric/1", "id": "x", "typo": true, "classes": {} }""");
        rejects("feature with both attr and ref", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "C": { "features": { "f": { "attr": "string", "ref": "C" } } } } }""");
        rejects("ref to an unknown class", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "C": { "features": { "f": { "ref": "Nope" } } } } }""");
        rejects("attr to an unknown datatype", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "C": { "features": { "f": { "attr": "Nope" } } } } }""");
        rejects("bad conflict token", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "C": { "features": { "f": { "attr": "string", "many": true, "conflict": "nonsense" } } } } }""");
    }

    @Test
    void rejectsSemanticViolationsTheMetaSchemaCannotExpress() {
        rejects("inheritance cycle", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "superTypes": ["B"] }, "B": { "superTypes": ["A"] } } }""");
        rejects("redeclared inherited feature", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "n": { "attr": "string" } } },
                               "B": { "superTypes": ["A"], "features": { "n": { "attr": "int" } } } } }""");
        rejects("opposite names no reference on the target", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "b": { "ref": "B", "opposite": "ghost" } } }, "B": {} } }""");
        rejects("id names a non-attribute", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "id": "b", "features": { "b": { "ref": "A" } } } } }""");
        rejects("undeclared import alias", """
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "A": { "features": { "f": { "ref": "org:Person" } } } } }""");
    }

    @Test
    void acceptsCrossMetamodelImportsWithDeclaredAliases() {
        Rubric r = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "imports": { "org": "https://example.org/metamodels/org/2.1" },
                  "classes": { "Writer": { "superTypes": ["org:Person"],
                                           "features": { "reviewer": { "ref": "org:Person" } } } } }""");
        assertEquals("https://example.org/metamodels/org/2.1", r.imports().get("org"));
        // a qualified reference resolves lexically; the imported type's existence is the loader's job, not the parser's.
        assertEquals("org:Person", assertInstanceOf(Reference.class, r.feature("Writer", "reviewer").orElseThrow()).type());
    }
}
