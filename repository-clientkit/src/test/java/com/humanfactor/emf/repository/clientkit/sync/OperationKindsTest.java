package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link OperationKinds#classify} maps each operation type to its semantic {@link OperationKind}. */
class OperationKindsTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    @Test
    void createAndDeleteAreDistinguishedByTheFlag() {
        assertEquals(OperationKind.CREATE,
                OperationKinds.classify(new CreateDeleteOperation(List.of(ModelElement.create(id("x"), "Person")), false)));
        assertEquals(OperationKind.DELETE,
                OperationKinds.classify(new CreateDeleteOperation(List.of(ModelElement.create(id("x"), "Person")), true)));
    }

    @Test
    void singleValuedChangesAreSet() {
        assertEquals(OperationKind.SET, OperationKinds.classify(new AttributeOperation(id("e"), "name", "old", "new")));
        assertEquals(OperationKind.SET,
                OperationKinds.classify(new SingleReferenceOperation(id("e"), "advisor", id("a"), id("b"))));
    }

    @Test
    void manyValuedAddAndRemoveFollowTheFlag() {
        assertEquals(OperationKind.ADD,
                OperationKinds.classify(new MultiReferenceOperation(id("e"), "items", true, 0, List.of(id("v")))));
        assertEquals(OperationKind.REMOVE,
                OperationKinds.classify(new MultiReferenceOperation(id("e"), "items", false, 0, List.of(id("v")))));
        assertEquals(OperationKind.ADD,
                OperationKinds.classify(new MultiAttributeOperation(id("e"), "tags", true, 0, List.of("v"))));
        assertEquals(OperationKind.REMOVE,
                OperationKinds.classify(new MultiAttributeOperation(id("e"), "tags", false, 0, List.of("v"))));
    }

    @Test
    void reordersAreMoveEvenThoughTheyExtendTheManyValuedOps() {
        assertEquals(OperationKind.MOVE,
                OperationKinds.classify(new MReferenceMoveOperation(id("e"), "items", id("v"), 2, 0)));
        assertEquals(OperationKind.MOVE,
                OperationKinds.classify(new MAttributeMoveOperation(id("e"), "tags", "v", 2, 0)));
    }

    @Test
    void aCompositeIsClassifiedAsComposite() {
        AttributeOperation leaf = new AttributeOperation(id("e"), "name", "a", "b");
        assertEquals(OperationKind.COMPOSITE, OperationKinds.classify(new CompositeOperation(List.of(leaf))));
    }
}
