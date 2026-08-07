package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Conflict detection over feature-map-valued features (FeatureMap; spec §8.4). A reference-valued entry names
 * the element it points at, so deleting that element concurrently with an add that references it is a
 * delete-vs-use hard conflict — and the reservation detector and the pairwise strategy agree, the same drop-in
 * equivalence the rest of the vocabulary has.
 */
class FeatureMapConflictTest {

    private final ReservationConflictDetector detector = new ReservationConflictDetector();
    private final FineGrainedConflictStrategy strategy = new FineGrainedConflictStrategy();

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private void assertBoth(Severity expected, AbstractOperation a, AbstractOperation b) {
        assertEquals(expected, strategy.conflicts(a, b), "strategy");
        assertEquals(expected, strategy.conflicts(b, a), "strategy (swapped)");
        assertEquals(expected, detector.severity(a, b), "reservation detector");
        assertEquals(expected, detector.severity(b, a), "reservation detector (swapped)");
    }

    @Test
    void deletingAnElementUsedAsaFeatureMapValueIsHard() {
        FeatureMapOperation add = new FeatureMapOperation(id("lib"), "books", true, 0,
                FeatureMapEntry.ref("borrowed", id("b1")));
        AbstractOperation deleteB1 =
                new CreateDeleteOperation(List.of(ModelElement.create(id("b1"), "Book")), true);
        assertBoth(Severity.HARD, add, deleteB1);
    }

    @Test
    void aDatatypeEntryDoesNotConflictWithanUnrelatedDelete() {
        FeatureMapOperation add = new FeatureMapOperation(id("lib"), "books", true, 0,
                FeatureMapEntry.datatype("note", "hello"));
        AbstractOperation deleteOther =
                new CreateDeleteOperation(List.of(ModelElement.create(id("x"), "Book")), true);
        assertBoth(Severity.NONE, add, deleteOther);
    }

    @Test
    void featureMapOpsOnDifferentElementsAreIndependent() {
        FeatureMapOperation onLib = new FeatureMapOperation(id("lib"), "books", true, 0,
                FeatureMapEntry.datatype("note", "a"));
        FeatureMapOperation onOther = new FeatureMapOperation(id("other"), "books", true, 0,
                FeatureMapEntry.datatype("note", "b"));
        assertBoth(Severity.NONE, onLib, onOther);
    }
}
