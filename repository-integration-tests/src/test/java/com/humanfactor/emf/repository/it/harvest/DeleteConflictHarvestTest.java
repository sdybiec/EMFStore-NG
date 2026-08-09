package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.NAME;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.ONE_TO_N;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.SINGLE_REF;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.TEST_ELEMENT;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.between;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Harvested from EMFStore's {@code ConflictDetectionDeleteTest}: a delete conflicts with any concurrent
 * operation that touches the deleted element — whether it edits the element's own feature, or names the
 * element as a reference value. Everything else is unaffected. Vellum's rule (spec §8.4) is
 * {@code isDelete(a) && refersTo(b, a.modelElementId())} → {@code HARD}.
 */
class DeleteConflictHarvestTest {

    private static AbstractOperation delete(String id) {
        return new CreateDeleteOperation(ModelElement.create(id(id), TEST_ELEMENT), true);
    }

    @Test
    void deleteVsAttributeEditOfTheSameElementIsHard() {
        // EMFStore: conflictDeleteAttributeChangesInDelObject / attVsDel.
        AbstractOperation edit = new AttributeOperation(id("x"), NAME, "old", "new");
        assertEquals(Severity.HARD, between(delete("x"), edit));
        assertEquals(Severity.HARD, between(edit, delete("x"))); // symmetric
    }

    @Test
    void deleteVsUnrelatedEditDoesNotConflict() {
        // EMFStore: noConflictDeleteUnrelated — editing a different element is untouched by the delete.
        AbstractOperation editOther = new AttributeOperation(id("y"), NAME, "old", "new");
        assertEquals(Severity.NONE, between(delete("x"), editOther));
    }

    @Test
    void deleteVsAReferencePointingAtTheDeletedElementIsHard() {
        // A single reference set to x, and a multi-reference add of x, both name the deleted element as a
        // value — EMFStore's conflictDeleteNonContainmentChangesInDeltree family.
        AbstractOperation singleRefToX = new SingleReferenceOperation(id("y"), SINGLE_REF, null, id("x"));
        AbstractOperation multiAddX = new MultiReferenceOperation(id("y"), ONE_TO_N, true, 0, List.of(id("x")));
        assertEquals(Severity.HARD, between(delete("x"), singleRefToX));
        assertEquals(Severity.HARD, between(delete("x"), multiAddX));
    }

    @Test
    void deleteVsMoveOfTheDeletedElementIsHard() {
        // EMFStore: conflictDeleteMoveChangesInDeltree — moving the deleted element within a reference.
        AbstractOperation moveX = new MReferenceMoveOperation(id("y"), ONE_TO_N, id("x"), 0, 1);
        assertEquals(Severity.HARD, between(delete("x"), moveX));
    }
}
