package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MapOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Conflict detection over map-valued features (EMap; spec §8.4). A map entry is a keyed slot: two operations
 * that set the same {@code (element, feature, key)} to different values contradict. The reservation detector
 * (the {@link Reservations.MapKey} claim) and the pairwise {@link FineGrainedConflictStrategy} agree on every
 * case — the same drop-in equivalence the rest of the vocabulary has.
 */
class MapKeyConflictTest {

    private final ReservationConflictDetector detector = new ReservationConflictDetector();
    private final FineGrainedConflictStrategy strategy = new FineGrainedConflictStrategy();

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static MapOperation put(String key, Object value) {
        return new MapOperation(id("cfg"), "settings", key, null, MapValue.datatype(value));
    }

    private static MapOperation remove(String key, Object was) {
        return new MapOperation(id("cfg"), "settings", key, MapValue.datatype(was), null);
    }

    /** Both graders must return the same severity, in both directions. */
    private void assertBoth(Severity expected, AbstractOperation a, AbstractOperation b) {
        assertEquals(expected, strategy.conflicts(a, b), "strategy");
        assertEquals(expected, strategy.conflicts(b, a), "strategy (swapped)");
        assertEquals(expected, detector.severity(a, b), "reservation detector");
        assertEquals(expected, detector.severity(b, a), "reservation detector (swapped)");
    }

    @Test
    void twoPutsToTheSameKeyWithDifferentValuesAreHard() {
        assertBoth(Severity.HARD, put("theme", "dark"), put("theme", "light"));
    }

    @Test
    void twoPutsToTheSameKeyWithTheSameValueAgree() {
        assertBoth(Severity.NONE, put("theme", "dark"), put("theme", "dark"));
    }

    @Test
    void putVersusRemoveOfTheSameKeyIsHard() {
        assertBoth(Severity.HARD, put("theme", "dark"), remove("theme", "old"));
    }

    @Test
    void twoRemovesOfTheSameKeyAgree() {
        assertBoth(Severity.NONE, remove("theme", "a"), remove("theme", "b"));
    }

    @Test
    void differentKeysDoNotConflict() {
        assertBoth(Severity.NONE, put("theme", "dark"), put("size", "12"));
    }

    @Test
    void differentValueKinds_referenceVersusDatatype_conflict() {
        MapOperation asRef = new MapOperation(id("cfg"), "settings", "k", null, MapValue.ref(id("x")));
        MapOperation asDatatype = new MapOperation(id("cfg"), "settings", "k", null, MapValue.datatype("x"));
        assertBoth(Severity.HARD, asRef, asDatatype);
    }

    @Test
    void deletingAnElementUsedAsaMapValueIsHard() {
        // A reference-valued put names element x; concurrently deleting x is a delete-vs-use hard conflict.
        MapOperation putRef = new MapOperation(id("cfg"), "settings", "lead", null, MapValue.ref(id("x")));
        AbstractOperation deleteX =
                new CreateDeleteOperation(List.of(ModelElement.create(id("x"), "Person")), true);
        assertBoth(Severity.HARD, putRef, deleteX);
    }

    @Test
    void mapOpsOnDifferentElementsAreIndependent() {
        MapOperation onCfg = put("theme", "dark");
        MapOperation onOther = new MapOperation(id("other"), "settings", "theme", null, MapValue.datatype("light"));
        assertBoth(Severity.NONE, onCfg, onOther);
    }
}
