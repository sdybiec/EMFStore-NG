package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Ingress repair (ADR 0013 step 2): the deterministic, convergence-safe subset — dedup references + clamp to upper. */
class RubricNormalizerTest {

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "classes": {
                "Book": { "features": {
                  "keywords": { "attr": "string", "bounds": [0, 3] },
                  "tags":     { "attr": "string", "unique": true, "bounds": [0, 3] },
                  "primary":  { "ref": "Book" },
                  "related":  { "ref": "Book", "bounds": [0, 2] } } } } }""");

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    private static List<String> refs(Project p, String owner, String feature) {
        return p.element(id(owner)).references(feature).stream().map(ModelElementId::value).toList();
    }

    private static InMemoryProject project() {
        InMemoryProject p = new InMemoryProject();
        for (String b : List.of("b1", "b2", "b3", "b4")) {
            p.addElement(ModelElement.create(id(b), "Book"));
        }
        return p;
    }

    @Test
    void dedupesDuplicateReferenceTargets() {
        InMemoryProject p = project();
        p.element(id("b1")).references("related").addAll(List.of(id("b2"), id("b2"), id("b3")));

        RubricNormalizer.of(RUBRIC).repair(p);

        assertEquals(List.of("b2", "b3"), refs(p, "b1", "related"), "the repeated target b2 is dropped");
    }

    @Test
    void clampsAMultiValuedReferenceToItsUpperBound() {
        InMemoryProject p = project();
        p.element(id("b1")).references("related").addAll(List.of(id("b2"), id("b3"), id("b4"))); // upper is 2

        RubricNormalizer.of(RUBRIC).repair(p);

        assertEquals(List.of("b2", "b3"), refs(p, "b1", "related"), "the overflow target b4 is trimmed from the tail");
    }

    @Test
    void clampsASingleValuedReferenceToOneTarget() {
        InMemoryProject p = project();
        p.element(id("b1")).references("primary").addAll(List.of(id("b2"), id("b3"))); // single ref, upper 1

        RubricNormalizer.of(RUBRIC).repair(p);

        assertEquals(List.of("b2"), refs(p, "b1", "primary"), "a single-valued reference keeps one target");
    }

    @Test
    void clampsAMultiValuedAttributeButKeepsItsDuplicates() {
        InMemoryProject p = project();
        // keywords is a non-unique attribute (a bag): clamp trims the count but must not dedupe.
        p.element(id("b1")).attributeValues("keywords").addAll(List.of("a", "a", "b", "c")); // upper is 3

        RubricNormalizer.of(RUBRIC).repair(p);

        assertEquals(List.of("a", "a", "b"), p.element(id("b1")).attributeValues("keywords"),
                "attributes are bags — clamped to 3, the duplicate 'a' preserved");
    }

    @Test
    void dedupesAUniqueAttributeThenClamps() {
        InMemoryProject p = project();
        // tags is declared unique (a set): dedup drops the repeated 'a', then clamp trims to the upper bound of 3.
        p.element(id("b1")).attributeValues("tags").addAll(List.of("a", "a", "b", "c", "d"));

        RubricNormalizer.of(RUBRIC).repair(p);

        assertEquals(List.of("a", "b", "c"), p.element(id("b1")).attributeValues("tags"),
                "a unique attribute is deduped (one 'a') then clamped to 3");
    }

    @Test
    void leavesUnknownTypesUntouched() {
        InMemoryProject p = new InMemoryProject();
        ModelElement g = ModelElement.create(id("g1"), "Gadget"); // no such class
        g.references("related").addAll(List.of(id("g1"), id("g1")));
        p.addElement(g);

        RubricNormalizer.of(RUBRIC).repair(p);

        assertEquals(List.of("g1", "g1"), refs(p, "g1", "related"), "an unknown type is left exactly as it was");
    }

    @Test
    void repairIsIdempotent() {
        InMemoryProject p = project();
        p.element(id("b1")).references("related").addAll(List.of(id("b2"), id("b2"), id("b3"), id("b4")));

        RubricNormalizer.of(RUBRIC).repair(p);
        List<String> once = refs(p, "b1", "related");
        RubricNormalizer.of(RUBRIC).repair(p);

        assertEquals(once, refs(p, "b1", "related"), "repairing an already-repaired project changes nothing");
    }

    @Test
    void projectLiftRepairsAtIngress() {
        // The end-to-end ingress path: a malformed instance (a duplicate and an over-upper related list) lifts to a
        // repaired project without the caller invoking the normalizer explicitly.
        String instance = """
                [ { "@id": "b1", "type": "Book", "related": ["b2", "b2", "b3", "b4"] },
                  { "@id": "b2", "type": "Book" }, { "@id": "b3", "type": "Book" },
                  { "@id": "b4", "type": "Book" } ]""";

        Project p = RubricProjectLift.toProject(instance, RUBRIC);

        assertEquals(List.of("b2", "b3"), refs(p, "b1", "related"),
                "deduped (b2 once) then clamped to the upper bound of 2");
    }
}
