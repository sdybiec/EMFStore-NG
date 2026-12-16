package com.humanfactor.emf.repository.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ContainmentFacts;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the server's {@link ContainmentLoops} reports: a move that leaves its element inside itself, and only that. */
class ContainmentLoopsTest {

    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId A = ModelElementId.fromString("a");
    private static final ModelElementId B = ModelElementId.fromString("b");
    private static final ModelElementId C = ModelElementId.fromString("c");
    /** {@code items} and {@code children} contain; {@code related} only cites. */
    private static final ContainmentFacts FACTS = (type, feature) -> feature.equals("items") || feature.equals("children");

    private static Project base() {
        InMemoryProject p = new InMemoryProject();
        ModelElement lib = ModelElement.create(LIB, "Library");
        lib.references("items").addAll(List.of(A, B, C));
        p.addElement(lib);
        for (ModelElementId id : List.of(A, B, C)) {
            p.addElement(ModelElement.create(id, "Item"));
        }
        return p;
    }

    private static List<Violation> after(AbstractOperation... ops) {
        Project p = base();
        for (AbstractOperation op : ops) {
            op.apply(p);
        }
        return ContainmentLoops.closedBy(p, List.of(ops), FACTS);
    }

    @Test
    void aLoopThroughThreeReportsEachMovedElementInItOnce() {
        List<Violation> found = after(
                new ReparentOperation(A, LIB, "items", 0, B, "children", 0),
                new ReparentOperation(B, LIB, "items", 0, C, "children", 0),
                new CompositeOperation(List.of(new ReparentOperation(C, LIB, "items", 0, A, "children", 0))));
        // After the commit all three moved items sit inside the loop, so each move is reported, once.
        assertEquals(List.of("a", "b", "c"), found.stream().map(Violation::elementId).toList(), found::toString);
        assertTrue(found.stream().allMatch(v -> ContainmentLoops.CODE.equals(v.code())));
    }

    @Test
    void movesThatNestWithoutALoopReportNothing() {
        assertEquals(List.of(), after(
                new ReparentOperation(A, LIB, "items", 0, B, "children", 0),
                new ReparentOperation(B, LIB, "items", 0, C, "children", 0)));
    }

    @Test
    void aCycleOfCitationsIsNoContainmentLoop() {
        assertEquals(List.of(), after(
                new MultiReferenceOperation(A, "related", true, 0, List.of(B)),
                new MultiReferenceOperation(B, "related", true, 0, List.of(A)),
                new ReparentOperation(A, LIB, "items", 0, B, "children", 0)));
    }

    @Test
    void onlyACommitThatMovesSomethingIsJudged() {
        assertFalse(ContainmentLoops.movesAnything(List.of(new MultiReferenceOperation(A, "related", true, 0, List.of(B)))));
        assertTrue(ContainmentLoops.movesAnything(List.of(new CompositeOperation(
                List.of(new ReparentOperation(A, LIB, "items", 0, B, "children", 0))))));
    }
}
