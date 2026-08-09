package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.ONE_TO_N;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.SINGLE_REF;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.between;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Harvested from EMFStore's {@code ConflictDetectionReferenceTest} (conflictdetection.test): the reference
 * conflict catalog. The single-reference cases map cleanly to {@link SingleReferenceOperation}; the
 * multi-reference cases exercise Vellum's fine-grained index/kind truth table
 * ({@code FineGrainedConflictStrategy.referenceIndexSeverity}), where the {@code add/remove/move} interaction
 * and value overlap decide {@code HARD} vs {@code SOFT} vs {@code NONE}.
 *
 * <p>As with attributes, EMFStore treats a same-value single-reference set as a conflict, while Vellum
 * converges it to {@link Severity#NONE}; the harvested {@code sameTarget} case is written to Vellum's
 * semantics.
 */
class ReferenceConflictHarvestTest {

    // ---- single reference (SingleReferenceOperation) --------------------------

    @Test
    void settingASingleReferenceToDifferentTargetsConflicts() {
        // EMFStore: conflictSingleReference.
        AbstractOperation toA = new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("a"));
        AbstractOperation toB = new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("b"));
        assertEquals(Severity.HARD, between(toA, toB));
    }

    @Test
    void settingASingleReferenceToTheSameTargetConverges() {
        // EMFStore: noConflictSingleReferenceSameValue asserts a conflict; Vellum converges (class javadoc).
        AbstractOperation toA = new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("a"));
        AbstractOperation toAAgain = new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("a"));
        assertEquals(Severity.NONE, between(toA, toAAgain));
    }

    @Test
    void settingUnrelatedSingleReferencesDoesNotConflict() {
        // EMFStore: noConflictSingleReferenceUnrelated — different single-ref features.
        AbstractOperation ref = new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("a"));
        AbstractOperation otherRef = new SingleReferenceOperation(id("src"), "otherReference", null, id("b"));
        assertEquals(Severity.NONE, between(ref, otherRef));
    }

    // ---- multi reference (MultiReferenceOperation) truth table ----------------

    @Test
    void addingAndRemovingTheSameElementConflictsHard() {
        // EMFStore: conflictMultiReferenceRemoveVsSet family — add vs remove of the same value → HARD.
        AbstractOperation add = new MultiReferenceOperation(id("actor"), ONE_TO_N, true, 0, List.of(id("uc")));
        AbstractOperation remove = new MultiReferenceOperation(id("actor"), ONE_TO_N, false, 0, List.of(id("uc")));
        assertEquals(Severity.HARD, between(add, remove));
    }

    @Test
    void twoAddsOfTheSameElementAreASoftIndexConflict() {
        // EMFStore: noConflictMultiMultiReferenceSameChange — Vellum flags an ADD/ADD index conflict as SOFT
        // (auto-mergeable), a finer verdict than the upstream binary conflict/no-conflict.
        AbstractOperation add1 = new MultiReferenceOperation(id("actor"), ONE_TO_N, true, 0, List.of(id("uc")));
        AbstractOperation add2 = new MultiReferenceOperation(id("actor"), ONE_TO_N, true, 0, List.of(id("uc")));
        assertEquals(Severity.SOFT, between(add1, add2));
    }

    @Test
    void removingTheSameElementTwiceConverges() {
        // Both sides remove the same element → order-independent, no conflict.
        AbstractOperation remove1 = new MultiReferenceOperation(id("actor"), ONE_TO_N, false, 0, List.of(id("uc")));
        AbstractOperation remove2 = new MultiReferenceOperation(id("actor"), ONE_TO_N, false, 0, List.of(id("uc")));
        assertEquals(Severity.NONE, between(remove1, remove2));
    }

    @Test
    void unrelatedMultiReferenceElementsDoNotHardConflict() {
        // EMFStore: noConflictMultiMultiReferenceUnrelated — different elements added → at most a SOFT order.
        AbstractOperation addUc = new MultiReferenceOperation(id("actor"), ONE_TO_N, true, 0, List.of(id("uc")));
        AbstractOperation addOther = new MultiReferenceOperation(id("actor"), ONE_TO_N, true, 0, List.of(id("other")));
        assertEquals(Severity.SOFT, between(addUc, addOther));
    }
}
