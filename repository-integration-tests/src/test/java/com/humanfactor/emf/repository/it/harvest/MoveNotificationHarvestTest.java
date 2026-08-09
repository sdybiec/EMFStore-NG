package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.it.harvest.NotificationHarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Harvested from EMFStore's {@code MoveNotificationTest} (changetracking.test): reordering an element within
 * a multi-reference records exactly one {@link MReferenceMoveOperation} carrying the moved element and the
 * old/new indices — and no opposite op, since a move does not change the opposite target.
 */
class MoveNotificationHarvestTest {

    @SuppressWarnings("unchecked")
    @Test
    void movingWithinAMultiReferenceRecordsOneMoveOperation() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        EList<EObject> list = (EList<EObject>) a.eGet(s.f("oneToN"));
        list.add(s.node("x"));
        list.add(s.node("y"));
        list.add(s.node("z")); // [x, y, z]
        s.reset();

        list.move(2, 1); // move the element at index 1 (y) to index 2 -> [x, z, y]

        assertEquals(1, s.recorded().size()); // move alone; no opposite change
        MReferenceMoveOperation op = assertInstanceOf(MReferenceMoveOperation.class, s.recorded().get(0));
        assertEquals(id("a"), op.modelElementId());
        assertEquals("oneToN", op.featureName());
        assertEquals(id("y"), op.value());
        assertEquals(1, op.oldIndex());
        assertEquals(2, op.newIndex());
    }
}
