package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.eclipse.emf.ecore.EObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.NotificationHarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Harvested from EMFStore's {@code ReferenceNotificationTest} (changetracking.test): setting and unsetting a
 * <b>single reference with no opposite</b> records exactly one {@link SingleReferenceOperation} — the clean,
 * one-sided case (the opposite-bearing topologies are covered by {@link TopologyNotificationHarvestTest}).
 */
class SingleReferenceNotificationHarvestTest {

    @Test
    void settingASingleReferenceRecordsOneOperation() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        s.node("b");
        s.reset();

        a.eSet(s.f("singleRef"), s.resource.getEObject("b"));

        List<?> ops = s.recorded();
        assertEquals(1, ops.size()); // no opposite -> exactly one op
        SingleReferenceOperation op = assertInstanceOf(SingleReferenceOperation.class, ops.get(0));
        assertEquals(id("a"), op.modelElementId());
        assertEquals("singleRef", op.featureName());
        assertNull(op.oldValue());
        assertEquals(id("b"), op.newValue());
    }

    @Test
    void unsettingASingleReferenceRecordsANullTarget() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        a.eSet(s.f("singleRef"), s.node("b"));
        s.reset();

        a.eUnset(s.f("singleRef"));

        SingleReferenceOperation op = assertInstanceOf(SingleReferenceOperation.class, s.recorded().get(0));
        assertEquals(id("b"), op.oldValue());
        assertNull(op.newValue());
    }
}
