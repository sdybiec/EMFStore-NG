package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.ONE_TO_N;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.between;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Harvested from EMFStore's {@code ConflictDetectionMultiReferenceTest} — the add/remove/move interaction
 * table for an ordered multi-reference. EMFStore answers a binary conflict/no-conflict; Vellum grades
 * {@code HARD} / {@code SOFT} / {@code NONE} (see {@code FineGrainedConflictStrategy.referenceIndexSeverity}),
 * so the harvested cases pin the exact severity. Where the two disagree, the divergence is a graded-vs-binary
 * one and is noted.
 *
 * <p>Convention: {@code x}, {@code y} are referenced elements on element {@code a}'s {@link HarvestSupport#ONE_TO_N}.
 */
class MultiReferenceConflictHarvestTest {

    private static AbstractOperation add(String value, int index) {
        return new MultiReferenceOperation(id("a"), ONE_TO_N, true, index, List.of(id(value)));
    }

    private static AbstractOperation remove(String value, int index) {
        return new MultiReferenceOperation(id("a"), ONE_TO_N, false, index, List.of(id(value)));
    }

    private static AbstractOperation move(String value, int from, int to) {
        return new MReferenceMoveOperation(id("a"), ONE_TO_N, id(value), from, to);
    }

    // ---- same referenced element (Table 1) ------------------------------------

    @Test
    void addVsRemoveOfTheSameElementIsHard() {
        // EMFStore: conflictAddRemoveSameObject.
        assertEquals(Severity.HARD, between(add("x", 0), remove("x", 0)));
    }

    @Test
    void twoAddsOfTheSameElementAreASoftIndexConflict() {
        // EMFStore distinguishes index 0 (noConflictAddAddSameObjectSameIndex) from non-zero
        // (conflictAddAddSameObjectSameIndexNonZero); Vellum grades any add/add of the same element SOFT
        // (an auto-mergeable index conflict) regardless of index.
        assertEquals(Severity.SOFT, between(add("x", 0), add("x", 0)));
        assertEquals(Severity.SOFT, between(add("x", 0), add("x", 2)));
    }

    @Test
    void removingTheSameElementTwiceConverges() {
        // EMFStore: conflictRemoveRemoveSameObject flags this; Vellum converges it to NONE — two removes of
        // the same element are order-independent and idempotent.
        assertEquals(Severity.NONE, between(remove("x", 0), remove("x", 1)));
    }

    @Test
    void addOrMoveOfTheSameElementIsSoftAndRemoveOrMoveConverges() {
        // EMFStore: conflictAddMoveSameObject / conflictMoveMoveSameObjectDifferentIndex (graded SOFT here);
        // remove-vs-move of the same element is order-independent (NONE).
        assertEquals(Severity.SOFT, between(add("x", 0), move("x", 0, 1)));   // add / move
        assertEquals(Severity.SOFT, between(move("x", 0, 1), move("x", 0, 2))); // move / move
        assertEquals(Severity.NONE, between(remove("x", 0), move("x", 0, 1))); // remove / move
    }

    // ---- different referenced elements (Table 2) ------------------------------

    @Test
    void differentElementsRemoveRemoveConverges() {
        // EMFStore: noConflictRemoveRemoveDifferentObject.
        assertEquals(Severity.NONE, between(remove("x", 0), remove("y", 1)));
    }

    @Test
    void differentElementsOtherInteractionsAreSoftNotHard() {
        // EMFStore: the noConflict*DifferentObject family. On different elements only remove/remove is
        // order-independent; every other interaction is a SOFT (auto-mergeable) ordering concern, never HARD.
        assertEquals(Severity.SOFT, between(add("x", 0), add("y", 0)));       // add / add
        assertEquals(Severity.SOFT, between(add("x", 0), remove("y", 0)));    // add / remove
        assertEquals(Severity.SOFT, between(remove("x", 0), move("y", 0, 1))); // remove / move
        assertEquals(Severity.SOFT, between(move("x", 0, 1), move("y", 0, 2))); // move / move
    }
}
