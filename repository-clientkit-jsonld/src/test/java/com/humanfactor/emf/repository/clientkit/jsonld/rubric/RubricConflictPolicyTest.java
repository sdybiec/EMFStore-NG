package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Deriving a FeatureConflictPolicy from a Rubric's per-feature ordering and conflict declarations. */
class RubricConflictPolicyTest {

    @Test
    void derivesUnorderedAndKeyedFromTheRubric() {
        FeatureConflictPolicy policy = RubricConflictPolicy.of(RubricParserTest.extlibrary());

        // Book.tags is declared many + ordered:false → unordered.
        assertFalse(policy.isOrdered("tags"), "ordered:false → unordered");
        // Library.books is declared conflict "keyed:isbn" → keyed by isbn.
        assertEquals(Optional.of("isbn"), policy.uniqueKey("books"));
        // Library.writers is a plain many containment → the default (ordered, unkeyed).
        assertTrue(policy.isOrdered("writers"));
        assertEquals(Optional.empty(), policy.uniqueKey("writers"));
        // a single-valued feature carries no list policy.
        assertTrue(policy.isOrdered("name"));
        assertEquals(Optional.empty(), policy.uniqueKey("name"));
    }

    @Test
    void leavesJoinAndOrderedFeaturesAtTheDefault() {
        FeatureConflictPolicy policy = RubricConflictPolicy.of(RubricParser.parse("""
                { "$grammar": "vellum/rubric/1", "id": "x",
                  "classes": { "C": { "features": {
                    "counter": { "attr": "int", "many": true, "conflict": "join:gcounter" },
                    "steps":   { "attr": "string", "many": true } } } } }"""));
        // join:* is a JoinMergePolicy concern, not a FeatureConflictPolicy relaxation → stays ordered/unkeyed.
        assertTrue(policy.isOrdered("counter"));
        assertEquals(Optional.empty(), policy.uniqueKey("counter"));
        assertTrue(policy.isOrdered("steps"));
    }
}
