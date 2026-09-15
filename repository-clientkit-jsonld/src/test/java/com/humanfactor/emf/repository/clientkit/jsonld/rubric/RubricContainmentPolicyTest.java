package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ContainmentPolicy;

import org.junit.jupiter.api.Test;

/**
 * {@link RubricContainmentPolicy} — the metamodel scan that answers "does this feature hold children" for a
 * Rubric-described model, and the Rubric half of what {@code EcoreContainmentPolicyTest} pins for Ecore.
 */
class RubricContainmentPolicyTest {

    private static final Rubric DOC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/doc/1",
              "classes": {
                "Doc":       { "features": {
                  "body":  { "ref": "Paragraph", "containment": true, "many": true },
                  "cite":  { "ref": "Source" },
                  "title": { "attr": "string" } } },
                "Paragraph": { "features": {
                  "content": { "featureMap": {
                    "text": { "attr": "string" },
                    "bold": { "ref": "Bold", "containment": true } } } } },
                "Aside":     { "features": {
                  "open":  { "featureMap": { "any": { "any": "##local" } } } } },
                "Flat":      { "features": {
                  "links": { "featureMap": {
                    "note": { "attr": "string" },
                    "see":  { "ref": "Source" } } } } },
                "Bold":      { "features": { "weight": { "attr": "int" } } },
                "Source":    { "features": { "url":    { "attr": "string" } } } } }""");

    private static final ContainmentPolicy POLICY = RubricContainmentPolicy.of(DOC);

    @Test
    void aContainmentReferenceIsContainmentAndACrossReferenceIsNot() {
        assertTrue(POLICY.isContainment("body"), "declared containment: true");
        assertFalse(POLICY.isContainment("cite"), "a reference that points without owning");
        assertFalse(POLICY.isContainment("title"), "an attribute holds datatypes, not children");
    }

    /**
     * The branch a reader skips. A feature map's name is what a delete cascade and the containment invariants key
     * on, so a policy that read references alone would call a paragraph's mixed content a set of cross-references
     * and leave its bold runs behind — the defect that had to be fixed in {@code JsonLdEditor.remove}.
     */
    @Test
    void aFeatureMapHoldingAContainmentMemberIsContainment() {
        assertTrue(POLICY.isContainment("content"),
                "`content` mixes text with a contained Bold; the map owns what its containment members hold");
    }

    /** Open content is containment — the grammar says so and {@code RubricProjectLift} grafts the child in. */
    @Test
    void aFeatureMapWithAWildcardIsContainment() {
        assertTrue(POLICY.isContainment("open"), "a wildcard admits open content, and open content is owned");
    }

    /** A feature map can also hold nothing it owns, and then it is not containment. */
    @Test
    void aFeatureMapOfAttributesAndCrossReferencesIsNotContainment() {
        assertFalse(POLICY.isContainment("links"),
                "a datatype member and a non-containment ref member own nothing between them");
    }

    /**
     * A name this metamodel never declared is not containment, and asking does not throw. Consumers ask about the
     * features the <em>data</em> holds — a delete walks whatever edges an element carries — and the neutral engine
     * allows an element to carry a feature no schema declared.
     */
    @Test
    void anUndeclaredFeatureIsNotContainment() {
        assertFalse(POLICY.isContainment("nothing-declares-this"));
    }

    /**
     * The collapse is per name and in the owning direction, as in Ecore: one class declaring a name as containment
     * makes that name containment for every class. Lossy on purpose — treating an edge as owned keeps a child
     * inside its parent's delete closure, where the opposite error strands it silently.
     */
    @Test
    void aNameThatIsContainmentAnywhereIsContainmentEverywhere() {
        Rubric shared = RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/shared/1",
                  "classes": {
                    "Owner":    { "features": { "parts": { "ref": "Part", "containment": true, "many": true } } },
                    "Pointer":  { "features": { "parts": { "ref": "Part", "many": true } } },
                    "Part":     { "features": { "n": { "attr": "int" } } } } }""");

        assertTrue(RubricContainmentPolicy.of(shared).isContainment("parts"),
                "Owner.parts is containment, so the NAME is — Pointer.parts is collapsed into it");
    }
}
