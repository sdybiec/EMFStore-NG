package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.ONE_TO_N;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.el;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.project;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Harvested from EMFStore's {@code MultiReferenceMoveOperationTest} (recording.test): moving an element
 * within an ordered multi-reference, and the reverse restoring the original order. The upstream test edits
 * an {@code EList} and asserts on the <em>recorded</em> operation; here the {@link MReferenceMoveOperation}
 * is constructed directly and applied to a {@link Project}, which is Vellum's model. Two robustness cases
 * (absent value, same-index) exercise the spec §4.2 "apply never throws; may be a no-op" contract that the
 * harvest makes it natural to pin down.
 */
class MultiReferenceMoveHarvestTest {

    @Test
    void aMoveReordersTheReferenceList() {
        // actor.nonContained_1ToN = [uc1, uc2, uc3]
        Project p = project("actor", "uc1", "uc2", "uc3");
        el(p, "actor").references(ONE_TO_N).add(id("uc1"));
        el(p, "actor").references(ONE_TO_N).add(id("uc2"));
        el(p, "actor").references(ONE_TO_N).add(id("uc3"));

        // Move uc2 from index 1 to index 2 (the upstream EList.move(2, 1)).
        MReferenceMoveOperation move = new MReferenceMoveOperation(id("actor"), ONE_TO_N, id("uc2"), 1, 2);
        move.apply(p);

        assertEquals(List.of(id("uc1"), id("uc3"), id("uc2")), el(p, "actor").references(ONE_TO_N));
        assertEquals(1, move.oldIndex());
        assertEquals(2, move.newIndex());
        assertEquals(id("uc2"), move.value());
        assertEquals(ONE_TO_N, move.featureName());
        assertEquals(id("actor"), move.modelElementId());
    }

    @Test
    void theReverseOfAMoveRestoresTheOriginalOrder() {
        Project p = project("actor", "uc1", "uc2", "uc3");
        el(p, "actor").references(ONE_TO_N).add(id("uc1"));
        el(p, "actor").references(ONE_TO_N).add(id("uc2"));
        el(p, "actor").references(ONE_TO_N).add(id("uc3"));

        MReferenceMoveOperation move = new MReferenceMoveOperation(id("actor"), ONE_TO_N, id("uc2"), 1, 2);
        move.apply(p);
        MReferenceMoveOperation reverse = move.reverse();

        // The reverse swaps the indices, carrying the same referenced element and feature.
        assertEquals(2, reverse.oldIndex());
        assertEquals(1, reverse.newIndex());
        assertEquals(id("uc2"), reverse.value());
        assertEquals(ONE_TO_N, reverse.featureName());

        reverse.apply(p);
        assertEquals(List.of(id("uc1"), id("uc2"), id("uc3")), el(p, "actor").references(ONE_TO_N));
    }

    @Test
    void movingAnAbsentValueIsANoOp() {
        Project p = project("actor", "uc1", "uc2");
        el(p, "actor").references(ONE_TO_N).add(id("uc1"));
        el(p, "actor").references(ONE_TO_N).add(id("uc2"));

        // uc3 is not in the list — apply must be a zero-effect no-op, not a throw or a spurious insert.
        new MReferenceMoveOperation(id("actor"), ONE_TO_N, id("uc3"), 0, 1).apply(p);

        assertEquals(List.of(id("uc1"), id("uc2")), el(p, "actor").references(ONE_TO_N));
    }

    @Test
    void movingToTheSameIndexIsIdentity() {
        Project p = project("actor", "uc1", "uc2", "uc3");
        el(p, "actor").references(ONE_TO_N).add(id("uc1"));
        el(p, "actor").references(ONE_TO_N).add(id("uc2"));
        el(p, "actor").references(ONE_TO_N).add(id("uc3"));

        new MReferenceMoveOperation(id("actor"), ONE_TO_N, id("uc2"), 1, 1).apply(p);

        assertEquals(List.of(id("uc1"), id("uc2"), id("uc3")), el(p, "actor").references(ONE_TO_N));
    }
}
