package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.NAME;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.TEST_ELEMENT;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code CreateDeleteOperationTest} (recording.test): the create/delete round trip
 * over a <b>multi-element subtree</b> (the {@code complexDelete} / {@code clearContainmentTree} family) —
 * create is the reverse of delete, and a delete captures enough to restore every element's state. Vellum's
 * generic {@code AlgebraAxiomsTest} covers the single-element case; this pins the subtree case and delete
 * robustness.
 */
class CreateDeleteSemanticsHarvestTest {

    /** A parent element and a contained child, each carrying a name. */
    private List<ModelElement> subtree() {
        ModelElement parent = ModelElement.create(id("p"), TEST_ELEMENT);
        parent.setAttribute(NAME, "parent");
        ModelElement child = ModelElement.create(id("c"), TEST_ELEMENT);
        child.setAttribute(NAME, "child");
        parent.references("containedElements").add(id("c"));
        return List.of(parent, child);
    }

    @Test
    void creatingASubtreeAddsEveryElementAndReverseDeletesThem() {
        // EMFStore: complexCreateTest / testCreateReverse.
        CreateDeleteOperation create = new CreateDeleteOperation(subtree(), false);
        InMemoryProject p = new InMemoryProject();

        create.apply(p);
        assertTrue(p.contains(id("p")));
        assertTrue(p.contains(id("c")));

        create.reverse().apply(p); // a delete of the whole subtree
        assertFalse(p.contains(id("p")));
        assertFalse(p.contains(id("c")));
    }

    @Test
    void deletingASubtreeAndReversingRestoresEveryElementWithItsState() {
        // EMFStore: complexDeleteElementReverseTest / testClearContainmentTreeReverse.
        InMemoryProject p = new InMemoryProject();
        new CreateDeleteOperation(subtree(), false).apply(p); // seed the subtree

        CreateDeleteOperation delete = new CreateDeleteOperation(subtree(), true);
        delete.apply(p);
        assertFalse(p.contains(id("p")));
        assertFalse(p.contains(id("c")));

        delete.reverse().apply(p); // create restores both, with their captured state
        assertEquals("parent", p.element(id("p")).getAttribute(NAME));
        assertEquals("child", p.element(id("c")).getAttribute(NAME));
        assertEquals(List.of(id("c")), p.element(id("p")).references("containedElements"));
    }

    @Test
    void deletingAnAbsentElementIsANoOp() {
        // Robustness (spec §4.2): deleting what is not there does not throw.
        InMemoryProject p = new InMemoryProject();
        new CreateDeleteOperation(ModelElement.create(id("ghost"), TEST_ELEMENT), true).apply(p);
        assertFalse(p.contains(id("ghost")));
    }
}
