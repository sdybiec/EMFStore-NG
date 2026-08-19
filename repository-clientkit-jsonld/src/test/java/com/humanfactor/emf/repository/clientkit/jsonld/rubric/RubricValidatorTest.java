package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricValidator.Strictness;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Instance-conformance validation of a neutral {@code Project} against a {@link Rubric} (ADR 0013, step 1). */
class RubricValidatorTest {

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "enums": { "Color": ["RED", "GREEN", "BLUE"] },
              "datatypes": { "Isbn": { "base": "string", "pattern": "[0-9]{13}" } },
              "classes": {
                "Entity": { "abstract": true, "features": { "note": { "attr": "string" } } },
                "Book": { "features": {
                  "title":   { "attr": "string", "required": true },
                  "color":   { "attr": "Color" },
                  "isbn":    { "attr": "Isbn" },
                  "tags":    { "attr": "string", "bounds": [0, 2] },
                  "aliases": { "attr": "string", "unique": true, "bounds": [0, 5] },
                  "author":  { "ref": "Writer", "required": true },
                  "related": { "ref": "Book", "many": true } } },
                "Writer": { "features": { "name": { "attr": "string" } } } } }""");

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    private static List<Violation> validate(InMemoryProject p) {
        return RubricValidator.of(RUBRIC).validate(p);
    }

    private static Set<String> codes(List<Violation> violations) {
        return violations.stream().map(Violation::code).collect(Collectors.toSet());
    }

    /** A fully valid Book + its Writer. */
    private static InMemoryProject conforming() {
        InMemoryProject p = new InMemoryProject();
        ModelElement w = ModelElement.create(id("w1"), "Writer");
        w.setAttribute("name", "Ada");
        ModelElement b = ModelElement.create(id("b1"), "Book");
        b.setAttribute("title", "Engines");
        b.setAttribute("color", "RED");
        b.setAttribute("isbn", "9780262045630");
        b.attributeValues("tags").addAll(List.of("x", "y"));
        b.references("author").add(id("w1"));
        p.addElement(w);
        p.addElement(b);
        return p;
    }

    @Test
    void aConformingModelHasNoViolations() {
        assertTrue(validate(conforming()).isEmpty(), "a conforming model should produce no violations");
    }

    @Test
    void flagsMissingRequiredAttributeAndReference() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(id("b1"), "Book")); // no title, no author
        List<Violation> v = validate(p);
        assertEquals(Set.of("multiplicity"), codes(v));
        assertEquals(2, v.size(), "both the required title and the required author are missing");
        assertTrue(v.stream().anyMatch(x -> "title".equals(x.feature())));
        assertTrue(v.stream().anyMatch(x -> "author".equals(x.feature())));
    }

    @Test
    void flagsEnumAndPatternViolations() {
        InMemoryProject p = conforming();
        p.element(id("b1")).setAttribute("color", "PURPLE");     // not a Color literal
        p.element(id("b1")).setAttribute("isbn", "not-an-isbn"); // fails the Isbn pattern
        assertEquals(Set.of("enum-membership", "pattern"), codes(validate(p)));
    }

    @Test
    void flagsUpperBoundExceeded() {
        InMemoryProject p = conforming();
        p.element(id("b1")).attributeValues("tags").add("z"); // three tags, upper is 2
        List<Violation> v = validate(p);
        assertEquals(1, v.size());
        assertEquals("multiplicity", v.get(0).code());
        assertEquals("tags", v.get(0).feature());
    }

    @Test
    void flagsDanglingAndTypeMismatchedReferences() {
        InMemoryProject p = conforming();
        p.element(id("b1")).references("author").clear();
        p.element(id("b1")).references("author").add(id("ghost")); // dangling
        p.element(id("b1")).references("related").add(id("w1"));    // a Writer, not a Book
        assertEquals(Set.of("dangling-reference", "type-mismatch"), codes(validate(p)));
    }

    @Test
    void flagsDuplicateReferenceTarget() {
        InMemoryProject p = conforming();
        p.element(id("b1")).references("related").add(id("b1"));
        p.element(id("b1")).references("related").add(id("b1")); // same target twice
        List<Violation> v = validate(p);
        assertTrue(codes(v).contains("duplicate-reference"), "a repeated reference target is flagged");
    }

    @Test
    void flagsDuplicateValueOfAUniqueAttributeButNotABag() {
        InMemoryProject p = conforming();
        p.element(id("b1")).attributeValues("aliases").addAll(List.of("a", "a")); // unique attribute, repeated value
        assertTrue(codes(validate(p)).contains("duplicate-attribute"), "a repeated value of a unique attribute is flagged");

        InMemoryProject q = conforming();
        q.element(id("b1")).attributeValues("tags").add("x"); // tags already holds ["x","y"] — a bag now ["x","y","x"]
        // tags is not unique, so a repeated value is not a duplicate-attribute violation (it is over the upper bound of 2,
        // which is the only thing flagged here).
        assertEquals(Set.of("multiplicity"), codes(validate(q)));
    }

    @Test
    void flagsInstantiationOfAnAbstractClass() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(id("e1"), "Entity")); // Entity is abstract
        assertTrue(codes(validate(p)).contains("abstract-type"));
    }

    @Test
    void unknownTypeIsSkippedWhenLenientAndFlaggedWhenStrict() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(id("g1"), "Gadget")); // no such class

        assertTrue(RubricValidator.of(RUBRIC).validate(p).isEmpty(), "lenient skips an unknown type");

        List<Violation> strict = RubricValidator.of(RUBRIC, RubricResolver.none(), Strictness.STRICT).validate(p);
        assertEquals(Set.of("unknown-type"), codes(strict));
    }
}
