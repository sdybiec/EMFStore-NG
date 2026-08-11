package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers {@link AbstractOperation#involvedModelElements()} — the element set that scopes a project's history to a
 * single element (drill-down {@code vellum-rcp-history-browser.md} §8).
 */
class InvolvedModelElementsTest {

    private static final ModelElementId A = ModelElementId.fromString("A");
    private static final ModelElementId B = ModelElementId.fromString("B");
    private static final ModelElementId C = ModelElementId.fromString("C");

    @Test
    void primitiveInvolvesOnlyItsPrimaryElement() {
        AbstractOperation op = new AttributeOperation(A, "name", "old", "new");
        assertEquals(Set.of(A), op.involvedModelElements());
    }

    @Test
    void singleReferenceInvolvesBothEnds() {
        AbstractOperation op = new SingleReferenceOperation(A, "parent", B, C);
        assertEquals(Set.of(A, B, C), op.involvedModelElements());
    }

    @Test
    void singleReferenceUnsetInvolvesOnlyTheSetEnds() {
        AbstractOperation op = new SingleReferenceOperation(A, "parent", null, C);
        assertEquals(Set.of(A, C), op.involvedModelElements(), "a null end is not an involved element");
    }

    @Test
    void multiReferenceInvolvesTheReferencedElements() {
        AbstractOperation op = new MultiReferenceOperation(A, "items", true, 0, List.of(B, C));
        assertEquals(Set.of(A, B, C), op.involvedModelElements());
    }

    @Test
    void referenceMoveInvolvesTheMovedElement() {
        AbstractOperation op = new MReferenceMoveOperation(A, "items", B, 0, 2);
        assertEquals(Set.of(A, B), op.involvedModelElements());
    }

    @Test
    void compositeUnionsItsSubOperationsRecursively() {
        AbstractOperation inner = new CompositeOperation(List.of(
                new AttributeOperation(C, "name", null, "x")));
        AbstractOperation op = new CompositeOperation(List.of(
                new AttributeOperation(A, "name", null, "y"),
                new SingleReferenceOperation(A, "parent", null, B),
                inner));
        Set<ModelElementId> involved = op.involvedModelElements();
        assertTrue(involved.containsAll(Set.of(A, B, C)), "the composite reaches every nested element");
    }
}
