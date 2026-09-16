package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A reparent whose child is <b>already in the destination</b> detaches it from the source and adds nothing.
 *
 * <h2>The defect this was written for</h2>
 * {@link ReparentOperation#apply} inserted into the destination unconditionally. Every other multi-reference path
 * in this package honours {@code EReference.isUnique()} — the recorder skips a duplicate add, the merge trims a
 * synthesized redundant one — and this one did not, so a replay that found the child already in the destination
 * produced the same element twice in a containment feature: the one state the feature's entire meaning forbids.
 *
 * <h2>Why it needs no concurrency, which is what made it reachable</h2>
 * Found by the power-cut soak at seed 23, in a run with <b>one</b> actor's operations involved. A power cut
 * re-committed a batch that had already landed, and the replay composed two individually-harmless tolerances:
 *
 * <ol>
 *   <li>{@code MultiRef(P, parts, add [child])} succeeded, because the first pass had already moved the child to
 *       {@code Q} — so the add was not a duplicate <em>at the moment it ran</em>.</li>
 *   <li>{@code Reparent(child: P -> Q)} then removed it from {@code P} and added it to {@code Q}, beside itself.</li>
 * </ol>
 *
 * <p>Each operation is individually tolerant of a state that moved on, which is deliberate and documented on both.
 * Composed, they reach a state neither produces alone. That is the shape worth remembering: <b>tolerance is not
 * closed under composition</b>, and the replay path is where the compositions actually happen.
 *
 * <p>{@link #theDetachStillHappens()} pins the half that is a judgement rather than an obvious repair. Reaching
 * the guard means the child was in <em>both</em> containers, so removing the source edge converges on the state
 * the operation describes instead of preserving a violation it did not create.
 */
class AReparentNeverDuplicatesTheChildTest {

    private static final ModelElementId P = ModelElementId.fromString("P");
    private static final ModelElementId Q = ModelElementId.fromString("Q");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final String PARTS = "parts";

    /** P.parts = [child], Q.parts = [child] — the double containment a re-committed batch produces. */
    private static InMemoryProject childInBothContainers() {
        InMemoryProject project = new InMemoryProject();
        ModelElement p = ModelElement.create(P, "Node");
        p.references(PARTS).add(CHILD);
        project.addElement(p);
        ModelElement q = ModelElement.create(Q, "Node");
        q.references(PARTS).add(CHILD);
        project.addElement(q);
        project.addElement(ModelElement.create(CHILD, "Node"));
        return project;
    }

    private static ReparentOperation move() {
        return new ReparentOperation(CHILD, P, PARTS, 0, Q, PARTS, 0);
    }

    @Test
    void theChildIsNotAddedBesideItself() {
        InMemoryProject project = childInBothContainers();
        move().apply(project);
        assertEquals(List.of(CHILD), project.element(Q).references(PARTS),
                "the child was already in the destination, so the reparent must add nothing — a containment "
                        + "feature holding the same element twice is what SingleContainerConstraint reports");
    }

    @Test
    void theDetachStillHappens() {
        InMemoryProject project = childInBothContainers();
        move().apply(project);
        assertEquals(List.of(), project.element(P).references(PARTS),
                "reaching the guard means the child was in both containers; dropping the source edge is the "
                        + "repair, not a side effect — the operation converges on the state it describes");
    }

    /**
     * The property the two assertions above exist to protect, stated as the constraint the soak actually failed.
     * Asserting it here rather than only in the torture harness means the fix does not depend on a workload.
     */
    @Test
    void theResultSatisfiesSingleContainer() {
        InMemoryProject project = childInBothContainers();
        move().apply(project);
        List<IntegrityViolation> violations =
                new SingleContainerConstraint(ContainmentPolicy.of(Set.of(PARTS))).check(project);
        assertTrue(violations.isEmpty(), "the reparent must leave the model single-contained, got " + violations);
    }

    /** The ordinary case is unchanged: a child that is not in the destination is inserted there. */
    @Test
    void anOrdinaryMoveStillMoves() {
        InMemoryProject project = new InMemoryProject();
        ModelElement p = ModelElement.create(P, "Node");
        p.references(PARTS).add(CHILD);
        project.addElement(p);
        project.addElement(ModelElement.create(Q, "Node"));
        project.addElement(ModelElement.create(CHILD, "Node"));

        move().apply(project);

        assertEquals(List.of(), project.element(P).references(PARTS), "detached from the old parent");
        assertEquals(List.of(CHILD), project.element(Q).references(PARTS), "attached to the new one");
    }
}
