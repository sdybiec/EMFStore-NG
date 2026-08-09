package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.SINGLE_REF;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.el;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.project;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code SingleReferenceOperationTest} (recording.test): setting a single
 * reference, <b>unsetting</b> it (to {@code null}), and the reverse/double-reverse of each — plus a two-set
 * chain reversed in order.
 */
class SingleReferenceOperationSemanticsHarvestTest {

    private List<?> ref(Project p) {
        return el(p, "src").references(SINGLE_REF);
    }

    @Test
    void settingThenUnsettingClearsTheReferenceAndReverseRestoresIt() {
        // EMFStore: unsetSingleReference / setUnsetSingleReferenceToNull / reverseUnsetSingleReference.
        Project p = project("src", "t");
        new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("t")).apply(p);
        assertEquals(List.of(id("t")), ref(p));

        SingleReferenceOperation unset = new SingleReferenceOperation(id("src"), SINGLE_REF, id("t"), null);
        unset.apply(p);
        assertTrue(ref(p).isEmpty());

        unset.reverse().apply(p); // (null -> t)
        assertEquals(List.of(id("t")), ref(p));
    }

    @Test
    void doubleReverseOfAnUnsetIsTheOriginal() {
        // EMFStore: doubleReverseUnsetSingleReference.
        SingleReferenceOperation unset = new SingleReferenceOperation(id("src"), SINGLE_REF, id("t"), null);
        assertEquals(unset, unset.reverse().reverse());
    }

    @Test
    void applyThenReverseLeavesTheReferenceAsItWas() {
        // EMFStore: reverseSingleReference — apply then reverse is a round trip.
        Project p = project("src", "a", "b");
        el(p, "src").references(SINGLE_REF).add(id("a")); // base: src -> a
        SingleReferenceOperation set = new SingleReferenceOperation(id("src"), SINGLE_REF, id("a"), id("b"));
        set.apply(p);
        assertEquals(List.of(id("b")), ref(p));

        set.reverse().apply(p);
        assertEquals(List.of(id("a")), ref(p));
    }

    @Test
    void twoSetsReversedInOrderRestoreTheOriginal() {
        // EMFStore: changeSingleReferenceTwice — a->b then b->c, undone in reverse order back to a.
        Project p = project("src", "a", "b", "c");
        el(p, "src").references(SINGLE_REF).add(id("a"));
        SingleReferenceOperation first = new SingleReferenceOperation(id("src"), SINGLE_REF, id("a"), id("b"));
        SingleReferenceOperation second = new SingleReferenceOperation(id("src"), SINGLE_REF, id("b"), id("c"));
        first.apply(p);
        second.apply(p);
        assertEquals(List.of(id("c")), ref(p));

        second.reverse().apply(p);
        first.reverse().apply(p);
        assertEquals(List.of(id("a")), ref(p));
    }
}
