package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.ONE_TO_N;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.el;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.project;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code MultiReferenceOperationTest} (recording.test): adding and removing
 * <b>several</b> values at once, the apply/reverse round trip, "unsetting" a multi-reference (removing every
 * value), and index clamping when an add lands past the end.
 */
class MultiReferenceOperationSemanticsHarvestTest {

    private List<?> ref(Project p) {
        return el(p, "a").references(ONE_TO_N);
    }

    private static MultiReferenceOperation add(int index, String... values) {
        return new MultiReferenceOperation(id("a"), ONE_TO_N, true, index, ids(values));
    }

    private static MultiReferenceOperation remove(int index, String... values) {
        return new MultiReferenceOperation(id("a"), ONE_TO_N, false, index, ids(values));
    }

    private static List<com.humanfactor.emf.repository.model.ModelElementId> ids(String... values) {
        return java.util.Arrays.stream(values).map(HarvestSupport::id).toList();
    }

    @Test
    void addingManyValuesInsertsThemInOrderAndReverseRemovesThem() {
        // EMFStore: addManyMultiReference + reverseMultiReference.
        Project p = project("a", "x", "y", "z");
        MultiReferenceOperation add = add(0, "x", "y", "z");
        add.apply(p);
        assertEquals(List.of(id("x"), id("y"), id("z")), ref(p));

        add.reverse().apply(p);
        assertTrue(ref(p).isEmpty());
    }

    @Test
    void removingManyValuesDropsAllOfThem() {
        // EMFStore: removeManyMultiReference.
        Project p = project("a", "x", "y", "z");
        add(0, "x", "y", "z").apply(p);

        remove(0, "x", "z").apply(p);
        assertEquals(List.of(id("y")), ref(p));
    }

    @Test
    void unsettingAMultiReferenceRemovesEveryValueAndReverseRestoresThem() {
        // EMFStore: unsetMultiReferenceTest / reverseUnsetMultiReferenceTest — the "unset" is remove-all.
        Project p = project("a", "x", "y");
        add(0, "x", "y").apply(p);

        MultiReferenceOperation unset = remove(0, "x", "y");
        unset.apply(p);
        assertTrue(ref(p).isEmpty());

        unset.reverse().apply(p); // add [x, y] back at index 0
        assertEquals(List.of(id("x"), id("y")), ref(p));
    }

    @Test
    void addingPastTheEndClampsToAnAppend() {
        // Robustness: an out-of-range index does not throw; it clamps to the list size (spec §4.2).
        Project p = project("a", "x", "y");
        el(p, "a").references(ONE_TO_N).add(id("x"));
        add(99, "y").apply(p); // index 99 clamps to append
        assertEquals(List.of(id("x"), id("y")), ref(p));
    }
}
