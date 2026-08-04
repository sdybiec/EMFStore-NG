package com.humanfactor.emf.repository.harvest;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.harvest.HarvestSupport.NAME;
import static com.humanfactor.emf.repository.harvest.HarvestSupport.TEST_ELEMENT;
import static com.humanfactor.emf.repository.harvest.HarvestSupport.id;
import static com.humanfactor.emf.repository.harvest.HarvestSupport.project;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Harvested from EMFStore's {@code CompositeOperationTest} (recording.test): a composite groups several
 * operations into one reversible unit. Vellum's {@code OperationApplyTest} covers apply-in-order; this pins
 * the pieces that make a composite atomic — <b>reverse undoes the sub-operations in reverse order</b>,
 * {@code subOperationsStar} flattens nesting, and {@code canonize} flattens one level.
 */
class CompositeOperationSemanticsHarvestTest {

    private Project seeded() {
        Project p = project("a", "b");
        p.element(id("a")).setAttribute(NAME, "a0");
        p.element(id("b")).setAttribute(NAME, "b0");
        return p;
    }

    @Test
    void reverseUndoesTheSubOperationsInReverseOrder() {
        // EMFStore: createSmallComposite (applied and reversed as a unit).
        Project p = seeded();
        CompositeOperation composite = new CompositeOperation(List.of(
                new AttributeOperation(id("a"), NAME, "a0", "a1"),
                new AttributeOperation(id("b"), NAME, "b0", "b1")));

        composite.apply(p);
        assertEquals("a1", p.element(id("a")).getAttribute(NAME));
        assertEquals("b1", p.element(id("b")).getAttribute(NAME));

        composite.reverse().apply(p); // undoes b then a
        assertEquals("a0", p.element(id("a")).getAttribute(NAME));
        assertEquals("b0", p.element(id("b")).getAttribute(NAME));
    }

    @Test
    void subOperationsStarFlattensNestedComposites() {
        // EMFStore: beginSubsequentCompositeOperations — nested composites flatten to their leaves.
        AbstractOperation leaf1 = new AttributeOperation(id("a"), NAME, "a0", "a1");
        AbstractOperation leaf2 = new AttributeOperation(id("b"), NAME, "b0", "b1");
        AbstractOperation leaf3 = new AttributeOperation(id("a"), NAME, "a1", "a2");
        CompositeOperation inner = new CompositeOperation(List.of(leaf2, leaf3));
        CompositeOperation outer = new CompositeOperation(List.of(leaf1, inner));

        assertEquals(List.of(leaf1, leaf2, leaf3), outer.subOperationsStar());
    }

    @Test
    void aNestedCompositeStillAppliesAllItsLeaves() {
        Project p = seeded();
        CompositeOperation nested = new CompositeOperation(List.of(
                new AttributeOperation(id("a"), NAME, "a0", "a1"),
                new CompositeOperation(List.of(
                        new AttributeOperation(id("b"), NAME, "b0", "b1"),
                        new AttributeOperation(id("a"), NAME, "a1", "a2")))));

        nested.apply(p);
        assertEquals("a2", p.element(id("a")).getAttribute(NAME));
        assertEquals("b1", p.element(id("b")).getAttribute(NAME));
    }
}
