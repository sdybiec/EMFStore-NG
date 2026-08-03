package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FineGrainedConflictStrategyTest {

    private final FineGrainedConflictStrategy s = new FineGrainedConflictStrategy();

    private final ModelElementId e = ModelElementId.fromString("e");
    private final ModelElementId f = ModelElementId.fromString("f");
    private final ModelElementId x = ModelElementId.fromString("x");
    private final ModelElementId y = ModelElementId.fromString("y");

    private AttributeOperation attr(ModelElementId el, String feat, Object oldV, Object newV) {
        return new AttributeOperation(el, feat, oldV, newV);
    }

    // ---- attribute / single-valued --------------------------------------------

    @Test
    void sameAttributeDifferentValueIsHard() {
        assertEquals(Severity.HARD, s.conflicts(attr(e, "title", "a", "b"), attr(e, "title", "a", "c")));
    }

    @Test
    void sameAttributeSameValueIsNone() {
        assertEquals(Severity.NONE, s.conflicts(attr(e, "title", "a", "b"), attr(e, "title", "a", "b")));
    }

    @Test
    void differentFeatureOrElementIsNone() {
        assertEquals(Severity.NONE, s.conflicts(attr(e, "title", "a", "b"), attr(e, "subtitle", "a", "c")));
        assertEquals(Severity.NONE, s.conflicts(attr(e, "title", "a", "b"), attr(f, "title", "a", "c")));
    }

    @Test
    void singleReferenceDifferentTargetIsHard() {
        assertEquals(Severity.HARD, s.conflicts(
                new SingleReferenceOperation(e, "ref", null, x),
                new SingleReferenceOperation(e, "ref", null, y)));
    }

    // ---- delete ---------------------------------------------------------------

    @Test
    void deleteVersusAttributeOnSameElementIsHard() {
        AbstractOperation delete = new CreateDeleteOperation(ModelElement.create(e, "Book"), true);
        assertEquals(Severity.HARD, s.conflicts(delete, attr(e, "title", "a", "b")));
        assertEquals(Severity.HARD, s.conflicts(attr(e, "title", "a", "b"), delete)); // symmetric
    }

    @Test
    void deleteVersusReferenceNamingElementIsHard() {
        AbstractOperation delete = new CreateDeleteOperation(ModelElement.create(x, "Author"), true);
        AbstractOperation refToX = new SingleReferenceOperation(e, "writtenBy", null, x);
        assertEquals(Severity.HARD, s.conflicts(delete, refToX));
    }

    // ---- multi-reference severity tables (§8.5) -------------------------------

    @Test
    void addRemoveSameElementIsHard() {
        assertEquals(Severity.HARD, s.conflicts(
                new MultiReferenceOperation(e, "rs", true, 0, List.of(x)),
                new MultiReferenceOperation(e, "rs", false, 0, List.of(x))));
    }

    @Test
    void addSameElementIsSoftIndexConflict() {
        assertEquals(Severity.SOFT, s.conflicts(
                new MultiReferenceOperation(e, "rs", true, 0, List.of(x)),
                new MultiReferenceOperation(e, "rs", true, 1, List.of(x))));
    }

    @Test
    void addDifferentElementsIsSoft() {
        assertEquals(Severity.SOFT, s.conflicts(
                new MultiReferenceOperation(e, "rs", true, 0, List.of(x)),
                new MultiReferenceOperation(e, "rs", true, 0, List.of(y))));
    }

    @Test
    void removeSameElementIsNone() {
        assertEquals(Severity.NONE, s.conflicts(
                new MultiReferenceOperation(e, "rs", false, 0, List.of(x)),
                new MultiReferenceOperation(e, "rs", false, 0, List.of(x))));
    }

    @Test
    void moveSameElementIsSoft() {
        assertEquals(Severity.SOFT, s.conflicts(
                new MReferenceMoveOperation(e, "rs", x, 0, 2),
                new MReferenceMoveOperation(e, "rs", x, 1, 3)));
    }

    // ---- composition ----------------------------------------------------------

    @Test
    void compositeConflictsIfAnySubOperationConflicts() {
        AbstractOperation composite = new CompositeOperation(List.of(
                attr(e, "subtitle", null, "z"),
                attr(e, "title", "a", "b")));
        assertEquals(Severity.HARD, s.conflicts(composite, attr(e, "title", "a", "c")));
    }

    // ---- requires -------------------------------------------------------------

    @Test
    void operationRequiresElementCreate() {
        AbstractOperation create = new CreateDeleteOperation(ModelElement.create(e, "Book"), false);
        AbstractOperation setTitle = attr(e, "title", null, "b");
        assertEquals(true, s.requires(setTitle, create));
        assertEquals(false, s.requires(create, setTitle));
    }

    @Test
    void removeRequiresPriorAddOfSameValue() {
        AbstractOperation add = new MultiReferenceOperation(e, "rs", true, 0, List.of(x));
        AbstractOperation remove = new MultiReferenceOperation(e, "rs", false, 0, List.of(x));
        assertEquals(true, s.requires(remove, add));
        assertEquals(false, s.requires(add, remove));
    }
}
