package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Conflict detection over many-valued attributes (spec §8.5) — the datatype analogue of the multi-reference
 * index tables. Add-vs-remove of the same value is hard; ordering overlaps are soft and relax to none for an
 * unordered attribute; remove/remove never conflicts. The reservation detector ({@link Reservations.MultiAttribute})
 * and the pairwise {@link FineGrainedConflictStrategy} agree on every case, the same drop-in equivalence the rest
 * of the vocabulary has.
 */
class MultiAttributeConflictTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static MultiAttributeOperation add(String value) {
        return new MultiAttributeOperation(id("b"), "tags", true, 0, List.of(value));
    }

    private static MultiAttributeOperation remove(String value) {
        return new MultiAttributeOperation(id("b"), "tags", false, 0, List.of(value));
    }

    /** Both graders must return the same severity, in both directions, under the given policy. */
    private void assertBoth(FeatureConflictPolicy policy, Severity expected, AbstractOperation a, AbstractOperation b) {
        FineGrainedConflictStrategy strategy = new FineGrainedConflictStrategy(policy);
        ReservationConflictDetector detector = new ReservationConflictDetector(policy);
        assertEquals(expected, strategy.conflicts(a, b), "strategy");
        assertEquals(expected, strategy.conflicts(b, a), "strategy (swapped)");
        assertEquals(expected, detector.severity(a, b), "reservation detector");
        assertEquals(expected, detector.severity(b, a), "reservation detector (swapped)");
    }

    private void assertBoth(Severity expected, AbstractOperation a, AbstractOperation b) {
        assertBoth(FeatureConflictPolicy.defaults(), expected, a, b); // default = ordered
    }

    @Test
    void addVsRemoveOfTheSameValueIsHard() {
        assertBoth(Severity.HARD, add("epic"), remove("epic"));
    }

    @Test
    void twoAddsOfTheSameValueOrderedAreSoft() {
        assertBoth(Severity.SOFT, add("epic"), add("epic"));
    }

    @Test
    void twoRemovesOfTheSameValueAgree() {
        assertBoth(Severity.NONE, remove("epic"), remove("epic"));
    }

    @Test
    void twoAddsOfDifferentValuesOrderedAreSoft() {
        assertBoth(Severity.SOFT, add("epic"), add("classic"));
    }

    @Test
    void twoRemovesOfDifferentValuesAgree() {
        assertBoth(Severity.NONE, remove("epic"), remove("classic"));
    }

    @Test
    void anUnorderedAttributeRelaxesOrderingConflicts() {
        FeatureConflictPolicy unordered = FeatureConflictPolicy.builder().unordered("tags").build();
        assertBoth(unordered, Severity.NONE, add("epic"), add("classic")); // ordering conflict relaxes away
        assertBoth(unordered, Severity.NONE, add("epic"), add("epic"));    // same-value add/add too
        assertBoth(unordered, Severity.HARD, add("epic"), remove("epic")); // presence conflict is kept
    }

    @Test
    void editsOnDifferentElementsOrFeaturesAreIndependent() {
        assertBoth(Severity.NONE, add("epic"),
                new MultiAttributeOperation(id("other"), "tags", true, 0, List.of("epic")));
        assertBoth(Severity.NONE, add("epic"),
                new MultiAttributeOperation(id("b"), "genres", true, 0, List.of("epic")));
    }

    @Test
    void deletingTheEditedElementIsHard() {
        AbstractOperation deleteB = new CreateDeleteOperation(List.of(ModelElement.create(id("b"), "Book")), true);
        assertBoth(Severity.HARD, add("epic"), deleteB);
    }
}
