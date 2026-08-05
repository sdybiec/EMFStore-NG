package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
    void nonAdjacentInverseIsNotReordered() {
        // A and A⁻¹ straddle an independent edit B. They commute (different features), so [A, B, A⁻¹] ≡ [B] —
        // but canonization only cancels ADJACENT inverses and never reorders, so all three survive. A LIFO
        // command stack never produces this shape (you must undo B before A); it arises only from manual
        // recording. Documents the boundary: canonization is adjacency-based, not a commutation-aware minimizer.
        AbstractOperation opA = new AttributeOperation(book, "title", "v0", "v1");
        AbstractOperation opB = new AttributeOperation(book, "edition", "e0", "e1");
        List<AbstractOperation> ops = List.of(opA, opB, opA.reverse());
        assertEquals(3, Canonization.canonize(ops).size(), "a non-adjacent inverse is left in place");
        assertSemanticsPreserved(ops); // still semantics-preserving — it just isn't minimal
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
