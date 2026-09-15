package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.WireCodec;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The move as one operation: what it applies, what it reverses to, and the two answers that are deliberately
 * different widths — the narrow pairing key and the wide "what does this touch".
 */
class ReparentOperationTest {

    private static final ModelElementId OLD = ModelElementId.fromString("old");
    private static final ModelElementId NEW = ModelElementId.fromString("new");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final ModelElementId SIBLING = ModelElementId.fromString("sibling");

    /** {@code old.parts = [sibling, child]}, {@code new.parts = [] }. */
    private static InMemoryProject seeded() {
        InMemoryProject project = new InMemoryProject();
        ModelElement old = ModelElement.create(OLD, "Node");
        old.references("parts").add(SIBLING);
        old.references("parts").add(CHILD);
        project.addElement(old);
        project.addElement(ModelElement.create(NEW, "Node"));
        project.addElement(ModelElement.create(CHILD, "Node"));
        project.addElement(ModelElement.create(SIBLING, "Node"));
        return project;
    }

    private static ReparentOperation move() {
        return new ReparentOperation(CHILD, OLD, "parts", 1, NEW, "parts", 0);
    }

    @Test
    void applyDetachesFromOneContainerAndAttachesToTheOther() {
        InMemoryProject p = seeded();
        move().apply(p);

        assertEquals(List.of(SIBLING), p.element(OLD).references("parts"));
        assertEquals(List.of(CHILD), p.element(NEW).references("parts"));
    }

    @Test
    void applyAndReverseRestoreTheBaseExactly() {
        InMemoryProject p = seeded();
        ReparentOperation op = move();
        op.apply(p);
        op.reverse().apply(p);

        assertEquals(List.of(SIBLING, CHILD), p.element(OLD).references("parts"),
                "the child is back, and back at the index it left from");
        assertEquals(List.of(), p.element(NEW).references("parts"));
    }

    @Test
    void theReverseOfTheReverseIsTheOperation() {
        assertEquals(move(), move().reverse().reverse());
    }

    @Test
    void aChildThatIsNotWhereTheOperationSaysHasZeroEffect() {
        InMemoryProject p = seeded();
        p.element(OLD).references("parts").remove(CHILD);

        move().apply(p);

        assertEquals(List.of(), p.element(NEW).references("parts"),
                "a partial apply — attach without detach — is the orphan-or-duplicate case no invariant can report, "
                        + "so the operation does nothing rather than half of itself");
    }

    @Test
    void aMissingContainerHasZeroEffect() {
        InMemoryProject p = seeded();
        p.removeElement(NEW);

        move().apply(p);

        assertEquals(List.of(SIBLING, CHILD), p.element(OLD).references("parts"),
                "the child was not detached into nowhere");
    }

    @Test
    void anOutOfRangeNewIndexIsClampedRatherThanThrowing() {
        InMemoryProject p = seeded();
        new ReparentOperation(CHILD, OLD, "parts", 1, NEW, "parts", 99).apply(p);

        assertEquals(List.of(CHILD), p.element(NEW).references("parts"));
    }

    @Test
    void thePairingKeyIsTheChildAndTheFeatureIsTheOldOne() {
        ReparentOperation op = move();

        assertEquals(CHILD, op.modelElementId(),
                "keyed on the child, not on either parent — this is what lets FineGrainedConflictStrategy pair two "
                        + "reparents of one child on the rule it already has");
        assertEquals("parts", op.featureName());
        assertEquals("parts", op.oldFeature());
    }

    @Test
    void whatItTouchesIsWiderThanWhatItIsKeyedOn() {
        ReparentOperation op = move();

        assertEquals(Set.of(CHILD, OLD, NEW), op.involvedModelElements(),
                "a blast radius or a rejection closure has to see both parents; only the pairing key is narrowed");
        assertEquals(Set.of(FeatureTouch.of(OLD, "parts"), FeatureTouch.of(NEW, "parts")), op.involvedFeatures(),
                "the two features actually written — the child's own features are not touched at all");
    }

    @Test
    void agreementIsAboutTheDestinationOnly() {
        ReparentOperation mine = new ReparentOperation(CHILD, OLD, "parts", 1, NEW, "parts", 0);
        ReparentOperation atAnotherIndex = new ReparentOperation(CHILD, OLD, "parts", 1, NEW, "parts", 7);
        ReparentOperation elsewhere = new ReparentOperation(CHILD, OLD, "parts", 1, SIBLING, "parts", 0);
        ReparentOperation otherFeature = new ReparentOperation(CHILD, OLD, "parts", 1, NEW, "extras", 0);

        assertTrue(mine.agreesWith(atAnotherIndex),
                "two sides that put the child in the same container agree about containment; where in the list is "
                        + "an ordering question, and ordering is not what this operation exists to grade");
        assertTrue(!mine.agreesWith(elsewhere));
        assertTrue(!mine.agreesWith(otherFeature));
    }

    @Test
    void itSurvivesTheWireRoundTrip() {
        assertEquals(move(), WireCodec.decodeOp(WireCodec.encodeOp(move())));
        assertNotEquals(move(), new ReparentOperation(CHILD, OLD, "parts", 1, NEW, "parts", 4),
                "the indices are part of identity — they are what makes the reverse faithful");
    }
}
