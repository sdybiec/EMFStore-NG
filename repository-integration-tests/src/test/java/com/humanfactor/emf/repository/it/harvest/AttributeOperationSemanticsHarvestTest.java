package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.NAME;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.TEST_ELEMENT;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Harvested from EMFStore's {@code AttributeOperationTest} (recording.test): the attribute-operation edge
 * cases Vellum's generic {@code OperationApplyTest}/{@code AlgebraAxiomsTest} do not pin — <b>unset</b> (set
 * to {@code null}), setting a previously-unset attribute, the reverse and double-reverse of each, and a
 * two-edit chain reversed in order.
 */
class AttributeOperationSemanticsHarvestTest {

    private Project withName(String value) {
        InMemoryProject p = new InMemoryProject();
        ModelElement e = ModelElement.create(id("a"), TEST_ELEMENT);
        if (value != null) {
            e.setAttribute(NAME, value);
        }
        p.addElement(e);
        return p;
    }

    private Object name(Project p) {
        return p.element(id("a")).getAttribute(NAME);
    }

    @Test
    void unsettingAnAttributeClearsItAndReverseRestoresIt() {
        // EMFStore: unsetAttribute / unsetAttributeReverse.
        Project p = withName("old");
        AttributeOperation unset = new AttributeOperation(id("a"), NAME, "old", null);
        unset.apply(p);
        assertNull(name(p));

        unset.reverse().apply(p);
        assertEquals("old", name(p));
    }

    @Test
    void doubleReverseOfAnUnsetIsTheOriginal() {
        // EMFStore: unsetAttributeDoubleReverse — reverse().reverse() equals the operation.
        AttributeOperation unset = new AttributeOperation(id("a"), NAME, "old", null);
        assertEquals(unset, unset.reverse().reverse());
    }

    @Test
    void settingAPreviouslyUnsetAttributeReversesToUnset() {
        // EMFStore: setOfUnsettedAttributeReverse — old value is null, so the reverse unsets.
        Project p = withName(null);
        AttributeOperation set = new AttributeOperation(id("a"), NAME, null, "value");
        set.apply(p);
        assertEquals("value", name(p));

        set.reverse().apply(p); // (value -> null)
        assertNull(name(p));
    }

    @Test
    void twoEditsReversedInOrderRestoreTheOriginal() {
        // EMFStore: changeAttributeTwice + reverse — a->b then b->c, undone c->b then b->a.
        Project p = withName("a");
        AttributeOperation first = new AttributeOperation(id("a"), NAME, "a", "b");
        AttributeOperation second = new AttributeOperation(id("a"), NAME, "b", "c");
        first.apply(p);
        second.apply(p);
        assertEquals("c", name(p));

        second.reverse().apply(p);
        first.reverse().apply(p);
        assertEquals("a", name(p));
    }
}
