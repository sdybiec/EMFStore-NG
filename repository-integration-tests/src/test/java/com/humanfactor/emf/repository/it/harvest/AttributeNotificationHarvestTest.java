package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import org.eclipse.emf.ecore.EObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.NotificationHarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Harvested from EMFStore's {@code AttributeNotificationTest} (changetracking.test): a live attribute edit
 * becomes exactly one {@link AttributeOperation}, and an unset records a {@code null} new value.
 */
class AttributeNotificationHarvestTest {

    @Test
    void settingAnAttributeRecordsOneAttributeOperation() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        s.reset();

        a.eSet(s.f("name"), "N");

        List<AbstractOperation> ops = s.recorded();
        assertEquals(1, ops.size());
        AttributeOperation op = assertInstanceOf(AttributeOperation.class, ops.get(0));
        assertEquals(id("a"), op.modelElementId());
        assertEquals("name", op.featureName());
        assertNull(op.oldValue());
        assertEquals("N", op.newValue());
    }

    @Test
    void changingAnAttributeRecordsTheOldAndNewValues() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        a.eSet(s.f("name"), "old");
        s.reset();

        a.eSet(s.f("name"), "new");

        AttributeOperation op = assertInstanceOf(AttributeOperation.class, s.recorded().get(0));
        assertEquals("old", op.oldValue());
        assertEquals("new", op.newValue());
    }

    @Test
    void unsettingAnAttributeRecordsANullNewValue() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        a.eSet(s.f("name"), "N");
        s.reset();

        a.eUnset(s.f("name"));

        AttributeOperation op = assertInstanceOf(AttributeOperation.class, s.recorded().get(0));
        assertEquals("N", op.oldValue());
        assertNull(op.newValue());
    }
}
