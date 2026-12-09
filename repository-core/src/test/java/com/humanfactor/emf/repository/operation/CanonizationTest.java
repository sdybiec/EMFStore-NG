package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the sequence-level canonization axioms (spec §5.3), driven through {@link Canonization}:
 *
 * <ul>
 *   <li><b>Semantics preservation</b> — the canonized sequence applies to the same result as the original.
 *       This is the load-bearing axiom: canonization may only remove <i>redundant</i> history.</li>
 *   <li><b>Inverse-adjacent annihilation</b> — {@code [o, o⁻¹]} collapses to nothing (the undo shape, and
 *       create-then-delete).</li>
 *   <li><b>Sequential-set merge</b> — {@code A→B} then {@code B→C} becomes {@code A→C}; a round trip drops.</li>
 *   <li><b>Fixpoint</b> — collapsing one pair exposes and collapses the next.</li>
 *   <li><b>Idempotence</b> — canonizing a canonized sequence is a no-op.</li>
 * </ul>
 */
class CanonizationTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId a = ModelElementId.fromString("a");
    private final ModelElementId c = ModelElementId.fromString("c");
    private final ModelElementId d = ModelElementId.fromString("d");

    /** A project holding a Book with an "authors" list [a, c], title "v0", edition "e0", year "y0". */
    private InMemoryProject baseProject() {
        InMemoryProject p = new InMemoryProject();
        ModelElement bookEl = ModelElement.create(book, "Book");
        bookEl.setAttribute("title", "v0");
        bookEl.setAttribute("edition", "e0");
        bookEl.setAttribute("year", "y0");
        bookEl.references("authors").addAll(List.of(a, c));
        p.addElement(bookEl);
        return p;
    }

    private InMemoryProject applyAll(List<AbstractOperation> ops) {
        InMemoryProject p = baseProject();
        for (AbstractOperation op : ops) {
            op.apply(p);
        }
        return p;
    }

    /** Canonizing a sequence must not change what it does to a project. */
    private void assertSemanticsPreserved(List<AbstractOperation> ops) {
        assertEquals(applyAll(ops), applyAll(Canonization.canonize(ops)),
                "canonized sequence must apply to the same project state");
    }

    @Test
    void inverseAdjacentPairAnnihilates() {
        AbstractOperation set = new AttributeOperation(book, "title", "v0", "v1");
        List<AbstractOperation> ops = List.of(set, set.reverse());
        assertTrue(Canonization.canonize(ops).isEmpty(), "[o, o⁻¹] must cancel to nothing");
        assertSemanticsPreserved(ops);
    }

    @Test
    void createThenDeleteCollapses() {
        AbstractOperation create =
                new CreateDeleteOperation(ModelElement.create(ModelElementId.fromString("ch"), "Chapter"), false);
        List<AbstractOperation> ops = List.of(create, create.reverse()); // create then delete the same element
        assertTrue(Canonization.canonize(ops).isEmpty(), "create-then-delete of the same element collapses");
        assertSemanticsPreserved(ops);
    }

    @Test
    void sequentialAttributeSetsMerge() {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "title", "v1", "v2"));
        List<AbstractOperation> canon = Canonization.canonize(ops);
        assertEquals(1, canon.size(), "A→B then B→C merges to one op");
        assertEquals(new AttributeOperation(book, "title", "v0", "v2"), canon.get(0));
        assertSemanticsPreserved(ops);
    }

    @Test
    void sequentialSetsRoundTripToInertAndDrop() {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "title", "v1", "v0"));
        assertTrue(Canonization.canonize(ops).isEmpty(), "A→B then B→A is inert and drops");
        assertSemanticsPreserved(ops);
    }

    @Test
    void differentFeaturesAreNotMerged() {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "subtitle", "s0", "s1"));
        assertEquals(2, Canonization.canonize(ops).size(), "different features are independent");
        assertSemanticsPreserved(ops);
    }

    @Test
    void selfValuedSetIsDroppedAsInert() {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", "v0", "v0"),
                new AttributeOperation(book, "subtitle", "s0", "s1"));
        List<AbstractOperation> canon = Canonization.canonize(ops);
        assertEquals(1, canon.size(), "a no-op set drops");
        assertEquals(new AttributeOperation(book, "subtitle", "s0", "s1"), canon.get(0));
    }

    @Test
    void reductionRunsToFixpointExposingNewPairs() {
        // The inner edition-pair cancels, which makes the two title sets adjacent, which then merge to v0→v2.
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "edition", "e0", "e1"),
                new AttributeOperation(book, "edition", "e1", "e0"),
                new AttributeOperation(book, "title", "v1", "v2"));
        List<AbstractOperation> canon = Canonization.canonize(ops);
        assertEquals(List.of(new AttributeOperation(book, "title", "v0", "v2")), canon);
        assertSemanticsPreserved(ops);
    }

    @Test
    void compositeUndoPairAnnihilates() {
        // A command's composite followed by the inverse composite an undo records — the whole pair cancels.
        CompositeOperation command = new CompositeOperation(List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "edition", "e0", "e1")));
        List<AbstractOperation> ops = List.of(command, command.reverse());
        assertTrue(Canonization.canonize(ops).isEmpty(), "an edit composite and its undo composite cancel");
        assertSemanticsPreserved(ops);
    }

    @Test
    void consecutiveUndosCollapseEntirely() {
        // Three edits, then undo all three (LIFO) → [A, B, C, C⁻¹, B⁻¹, A⁻¹]. The fixpoint peels the nested
        // pairs inside-out: (C,C⁻¹) first, exposing (B,B⁻¹), then (A,A⁻¹).
        AbstractOperation cmdA = new AttributeOperation(book, "title", "v0", "v1");
        AbstractOperation cmdB = new AttributeOperation(book, "edition", "e0", "e1");
        AbstractOperation cmdC = new AttributeOperation(book, "year", "y0", "y1");
        List<AbstractOperation> ops = List.of(cmdA, cmdB, cmdC,
                cmdC.reverse(), cmdB.reverse(), cmdA.reverse());
        assertTrue(Canonization.canonize(ops).isEmpty(), "a nested LIFO undo run collapses to nothing");
        assertSemanticsPreserved(ops);
    }

    @Test
    void consecutiveCompositeUndosCollapseEntirely() {
        // The realistic shape: each command is a composite; undoing them in reverse records inverse composites,
        // and the whole nested run cancels.
        CompositeOperation cmdA = new CompositeOperation(List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "edition", "e0", "e1")));
        CompositeOperation cmdB = new CompositeOperation(List.of(
                new AttributeOperation(book, "year", "y0", "y1")));
        List<AbstractOperation> ops = List.of(cmdA, cmdB, cmdB.reverse(), cmdA.reverse());
        assertTrue(Canonization.canonize(ops).isEmpty(), "nested composite undos collapse to nothing");
        assertSemanticsPreserved(ops);
    }

    @Test
    void sameFeatureUndosCollapseViaMergeNotAnnihilation() {
        // Three sets on the SAME feature, then three undos. Adjacent pairs are sequential sets, so the merge
        // path (not annihilation) drives the collapse — the two backstops each other.
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "title", "v1", "v2"),
                new AttributeOperation(book, "title", "v2", "v3"),
                new AttributeOperation(book, "title", "v3", "v2"),
                new AttributeOperation(book, "title", "v2", "v1"),
                new AttributeOperation(book, "title", "v1", "v0"));
        assertTrue(Canonization.canonize(ops).isEmpty(), "same-feature undo run collapses via merge");
        assertSemanticsPreserved(ops);
    }

    @Test
    void anInverseAcrossASetOfAnotherSlotCancels() {
        // A and A⁻¹ straddle an independent set B of another slot. On the neutral model a set writes only its own slot,
        // so they commute and [A, B, A⁻¹] is [B]. Until 2026-12-09 this test asserted the opposite and said the shape
        // "arises only from manual recording": it does not, because the EMF recorder writes one set of a bidirectional
        // single reference as a set per end that moved, interleaved (design ledger, 2026-12-09).
        AbstractOperation opA = new AttributeOperation(book, "title", "v0", "v1");
        AbstractOperation opB = new AttributeOperation(book, "edition", "e0", "e1");
        List<AbstractOperation> ops = List.of(opA, opB, opA.reverse());
        assertEquals(List.of(opB), Canonization.canonize(ops), "the pair across another slot's set cancels");
        assertSemanticsPreserved(ops);
    }

    @Test
    void anythingButASetEndsTheStep() {
        // A list edit between them could reach a slot it does not name, so the two sets are left where they are.
        AbstractOperation opA = new AttributeOperation(book, "title", "v0", "v1");
        AbstractOperation add = new MultiReferenceOperation(book, "authors", true, 2, List.of(d));
        List<AbstractOperation> ops = List.of(opA, add, opA.reverse());
        assertEquals(3, Canonization.canonize(ops).size(), "a set and its inverse either side of a list edit");
        assertSemanticsPreserved(ops);
    }

    @Test
    void aBidirectionalSetAndItsReversalCancel() {
        // p0.left goes from p1 to p3 and back, as the recorder writes it: each end that moved, in EMF's order.
        ModelElementId p0 = ModelElementId.fromString("p0");
        ModelElementId p1 = ModelElementId.fromString("p1");
        ModelElementId p3 = ModelElementId.fromString("p3");
        List<AbstractOperation> ops = List.of(
                new SingleReferenceOperation(p1, "right", true, "left", p0, null),
                new SingleReferenceOperation(p3, "right", true, "left", null, p0),
                new SingleReferenceOperation(p0, "left", true, "right", p1, p3),
                new SingleReferenceOperation(p3, "right", true, "left", p0, null),
                new SingleReferenceOperation(p1, "right", true, "left", null, p0),
                new SingleReferenceOperation(p0, "left", true, "right", p3, p1));
        assertTrue(Canonization.canonize(ops).isEmpty(), "six operations that change nothing");

        InMemoryProject before = new InMemoryProject();
        for (ModelElementId id : List.of(p0, p1, p3)) {
            before.addElement(ModelElement.create(id, "Person"));
        }
        before.element(p0).references("left").add(p1);
        before.element(p1).references("right").add(p0);
        InMemoryProject after = (InMemoryProject) before.copy();
        for (AbstractOperation op : ops) {
            op.apply(after);
        }
        assertEquals(before, after, "and the six do change nothing on the neutral model");
    }

    // ---- reference & move operations: closing the structural-equality gap ----------------------------

    @Test
    void multiReferenceAddThenRemoveCancelsWhenIndexMatches() {
        // Add d at index 2, then remove d at the same index — the recorder-faithful undo shape (a remove is
        // recorded at indexOf(value), which for a freshly-added unique value is where the add put it). Since
        // apply removes positionally, this is the exact inverse and cancels.
        AbstractOperation add = new MultiReferenceOperation(book, "authors", true, 2, List.of(d));
        AbstractOperation remove = new MultiReferenceOperation(book, "authors", false, 2, List.of(d));
        assertEquals(add.reverse(), remove, "the remove at the add's index is its exact inverse");
        assertTrue(Canonization.canonize(List.of(add, remove)).isEmpty(),
                "add-then-remove at the same index is a no-op");
        assertSemanticsPreserved(List.of(add, remove));
    }

    @Test
    void multiReferenceAddThenRemoveOfaDuplicateDoesNotCollapse() {
        // Base authors = [a, c]. Add a second 'a' at the end, then remove the FIRST 'a' (index 0) — the shape
        // the recorder emits when a value repeats (removeFromReference records indexOf(value), the earlier
        // occurrence). This is a reorder [a, c] -> [c, a], NOT a no-op: the mismatched index must NOT be
        // treated as an undo, or two replicas of an ordered list with repeats would diverge (torture #2b).
        AbstractOperation add = new MultiReferenceOperation(book, "authors", true, 2, List.of(a));
        AbstractOperation remove = new MultiReferenceOperation(book, "authors", false, 0, List.of(a));
        assertNotEquals(add.reverse(), remove, "removing an earlier duplicate is not the add's inverse");
        assertEquals(2, Canonization.canonize(List.of(add, remove)).size(),
                "add-then-remove of a duplicate is a reorder, not a no-op — preserved");
        assertSemanticsPreserved(List.of(add, remove));
        assertEquals(List.of(c, a), applyAll(List.of(add, remove)).element(book).references("authors"),
                "the net effect is the reorder [a, c] -> [c, a]");
    }

    @Test
    void multiReferenceRemoveThenAddRequiresMatchingIndexToCancel() {
        // Removing c then re-adding it only cancels when re-added at its original position (index is
        // significant here — the reverse direction is NOT relaxed).
        AbstractOperation remove = new MultiReferenceOperation(book, "authors", false, 1, List.of(c));
        AbstractOperation addBack = new MultiReferenceOperation(book, "authors", true, 1, List.of(c));
        assertTrue(Canonization.canonize(List.of(remove, addBack)).isEmpty(),
                "re-adding at the original index restores the list — cancels");

        AbstractOperation addWrong = new MultiReferenceOperation(book, "authors", true, 0, List.of(c));
        assertEquals(2, Canonization.canonize(List.of(remove, addWrong)).size(),
                "re-adding at a different index reorders the list — not a no-op, so preserved");
    }

    @Test
    void multiReferenceUndoRunCollapses() {
        // Add two references (unique values, appended), then undo both LIFO. The recorder records each remove at
        // indexOf(value) — the value's own position — so the undo is a run of exact inverses that collapses
        // inside-out: [addD@2, addE@3, removeE@3, removeD@2] -> [addD@2, removeD@2] -> [].
        AbstractOperation addD = new MultiReferenceOperation(book, "authors", true, 2, List.of(d));
        AbstractOperation addE = new MultiReferenceOperation(book, "authors", true, 3,
                List.of(ModelElementId.fromString("e")));
        AbstractOperation removeE = new MultiReferenceOperation(book, "authors", false, 3,
                List.of(ModelElementId.fromString("e")));
        AbstractOperation removeD = new MultiReferenceOperation(book, "authors", false, 2, List.of(d));
        List<AbstractOperation> ops = List.of(addD, addE, removeE, removeD);
        assertTrue(Canonization.canonize(ops).isEmpty(), "a nested multi-reference add/undo run collapses");
        assertSemanticsPreserved(ops);
    }

    @Test
    void moveThenReverseCancels() {
        AbstractOperation move = new MReferenceMoveOperation(book, "authors", a, 0, 1);
        List<AbstractOperation> ops = List.of(move, move.reverse());
        assertTrue(Canonization.canonize(ops).isEmpty(), "a move then its reverse cancels");
        assertSemanticsPreserved(ops);
    }

    @Test
    void moveToTheSameIndexIsInert() {
        // a is at index 0 in the base; a well-formed move 0→0 is a no-op and drops.
        AbstractOperation selfMove = new MReferenceMoveOperation(book, "authors", a, 0, 0);
        assertTrue(Canonization.canonize(List.of(selfMove)).isEmpty(), "a move to the same index is inert");
        assertSemanticsPreserved(List.of(selfMove));
    }

    @Test
    void singleReferenceSequentialSetsMerge() {
        List<AbstractOperation> ops = List.of(
                new SingleReferenceOperation(book, "editor", null, a),
                new SingleReferenceOperation(book, "editor", a, c));
        List<AbstractOperation> canon = Canonization.canonize(ops);
        assertEquals(List.of(new SingleReferenceOperation(book, "editor", null, c)), canon,
                "null→a then a→c merges to null→c");
        assertSemanticsPreserved(ops);
    }

    @Test
    void singleReferenceRoundTripDrops() {
        // Set a reference then unset it. Canonization drops both. (No semantics assertion: the in-memory model
        // distinguishes an unset reference from a present-empty list — a representation artifact, not a
        // canonization difference — so applying the raw pair leaves editor=[] while the empty canonization
        // leaves it absent. Both mean "no editor".)
        List<AbstractOperation> ops = List.of(
                new SingleReferenceOperation(book, "editor", null, a),
                new SingleReferenceOperation(book, "editor", a, null));
        assertTrue(Canonization.canonize(ops).isEmpty(), "setting a reference then unsetting it drops");
    }

    @Test
    void selfValuedReferenceSetIsInert() {
        assertTrue(Canonization.canonize(List.of(new SingleReferenceOperation(book, "editor", a, a))).isEmpty(),
                "a reference set to its current value is inert");
    }

    @Test
    void nonReducibleSequenceIsPreservedInOrder() {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new SingleReferenceOperation(book, "editor", null, a),
                new MultiReferenceOperation(book, "authors", true, 2, List.of(c)));
        assertEquals(ops, Canonization.canonize(ops), "an already-minimal sequence is unchanged");
    }

    @Test
    void canonizationIsIdempotent() {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "x", "p", "q"),
                new AttributeOperation(book, "x", "q", "p"),
                new AttributeOperation(book, "title", "v1", "v2"));
        List<AbstractOperation> once = Canonization.canonize(ops);
        assertEquals(once, Canonization.canonize(once), "canonize∘canonize == canonize");
    }

    @Test
    void compositeCanonizeReducesItsOwnSubOperations() {
        // Reduction also applies inside a single composite's sub-operation list.
        CompositeOperation composite = new CompositeOperation(List.of(
                new AttributeOperation(book, "title", "v0", "v1"),
                new AttributeOperation(book, "title", "v1", "v2")));
        CompositeOperation canon = assertInstanceOf(CompositeOperation.class, composite.canonize());
        assertEquals(List.of(new AttributeOperation(book, "title", "v0", "v2")), canon.subOperations());
    }
}
