package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Sequence-level canonization of operation lists (spec §5.3). Where {@link AbstractOperation#canonize()}
 * normalizes a <i>single</i> operation (a composite flattens one nesting level), this reduces a
 * <i>sequence</i>:
 *
 * <ul>
 *   <li><b>Inverse-adjacent annihilation</b> — an operation immediately followed by its own
 *       {@code reverse()} cancels to nothing. This is the shape an undo records (the change recorder flushes
 *       undo as an inverse composite), and also a create-then-delete of the same element (a delete is the
 *       reverse of the create). Multi-reference add/remove cancellation is <b>index-exact</b>: {@code apply}
 *       removes positionally (see {@link MultiReferenceOperation#removeBlockOrValues}), so the true inverse of
 *       {@code add v@i} is {@code remove v@i}, which {@code b.equals(a.reverse())} catches even when {@code v}
 *       repeats — see {@link #cancels}.</li>
 *   <li><b>Sequential-set merge</b> — two sets of the same feature (attribute or single reference) on the same
 *       element where the first's new value feeds the second collapse: {@code A→B} then {@code B→C} becomes
 *       {@code A→C} (and a round trip {@code A→B} then {@code B→A} becomes inert and drops). The two need not be
 *       adjacent: sets of <em>other</em> slots between them are stepped over, because on the neutral model a set
 *       writes only its own slot, so sets of different slots commute. That is the shape one edit to a bidirectional
 *       single reference records — a set per end that moved, interleaved — so a set and its reversal cancel instead
 *       of surviving as six operations that change nothing and still conflict with the other user (design ledger,
 *       2026-12-09). Any other kind of operation ends the step, so nothing that reaches across slots is reordered
 *       past.</li>
 *   <li><b>Inert drop</b> — an operation that has become a no-op (a self-valued attribute or reference set, a
 *       move to the same index, an empty multi-reference or composite) is removed.</li>
 * </ul>
 *
 * <p>The reduced sequence applies identically to the input (canonization is semantics-preserving) but carries
 * no redundant history — so undo-then-commit stores a clean version instead of {@code [op, inverse]}.
 * Reduction runs to a fixpoint, since collapsing one pair can make a new pair adjacent
 * (e.g. {@code [A→B, x, x⁻¹, B→C]} → {@code [A→C]}).
 *
 * <p>Like the {@code apply}/{@code reverse} cancellation axiom it builds on (spec §4.2, §8), this assumes a
 * <b>well-formed history</b> — each operation recorded against the state that precedes it, so an attribute
 * set's {@code oldValue} is the actual prior value. That is exactly what the change recorders produce; it is
 * not valid to canonize a hand-assembled sequence whose operations were never applied in order.
 */
public final class Canonization {

    private Canonization() {
    }

    /** Canonizes each operation, then reduces the sequence — the list-level §5.3 entry point. */
    public static List<AbstractOperation> canonize(List<AbstractOperation> operations) {
        List<AbstractOperation> canonized = new ArrayList<>(operations.size());
        for (AbstractOperation op : operations) {
            canonized.add(op.canonize());
        }
        return dropRedundantDeletes(reduce(canonized));
    }

    /**
     * Drop a delete of an element an earlier operation in the sequence already deleted, with no re-create in
     * between — a redundant second delete. Well-formed history never produces one (you cannot delete an element
     * twice), so this is inert on the sequences the change recorders emit; it defends the commit path against a
     * duplicate delete that slipped into the pending log (e.g. an element deleted, then — after a stale editor
     * re-materialization showed it again — deleted a second time). The server would otherwise reject the whole
     * commit with "delete of unknown element", stranding every other edit in the batch. Runs at top level only; a
     * delete captured inside a composite keeps its subtree, which the composite needs to stay reversible.
     */
    private static List<AbstractOperation> dropRedundantDeletes(List<AbstractOperation> operations) {
        Set<ModelElementId> deleted = new HashSet<>();
        List<AbstractOperation> out = new ArrayList<>(operations.size());
        for (AbstractOperation op : operations) {
            if (op instanceof CreateDeleteOperation cd) {
                // Per ELEMENT, not per operation. These tracked cd.modelElementId() — the head — so a sequence
                // that deleted a subtree and then one of its members kept both: the member's id was never
                // registered as deleted by the subtree op, so the second delete looked new. The server then
                // refuses the package with "delete of unknown element", which is the exact refusal this method
                // exists to prevent and which its javadoc says strands every other edit in the batch.
                if (cd.isDelete()) {
                    List<ModelElement> stillLive = new ArrayList<>();
                    for (ModelElement element : cd.elements()) {
                        if (deleted.add(element.id())) {
                            stillLive.add(element);
                        }
                    }
                    if (stillLive.isEmpty()) {
                        continue; // every element already deleted earlier in this sequence — a no-op, drop it
                    }
                    if (stillLive.size() != cd.elements().size()) {
                        // Partly redundant: keep the elements still live. Semantics are preserved because the
                        // dropped ones were already gone at this point in the sequence, so deleting them here
                        // was a no-op — which is the axiom CanonizationTest holds this method to.
                        out.add(new CreateDeleteOperation(stillLive, true));
                        continue;
                    }
                } else {
                    for (ModelElement element : cd.elements()) {
                        deleted.remove(element.id()); // re-created, so a later delete of it is valid again
                    }
                }
            }
            out.add(op);
        }
        return out;
    }

    /**
     * Reduces an already per-operation-canonized sequence: drop inert operations, then repeatedly collapse the
     * first reducible adjacent pair (inverse annihilation or sequential-set merge) until none remain. Used by
     * {@link CompositeOperation#canonize()} on its own (already-canonized) sub-operations.
     */
    public static List<AbstractOperation> reduce(List<AbstractOperation> operations) {
        List<AbstractOperation> work = new ArrayList<>(operations.size());
        for (AbstractOperation op : operations) {
            if (!isInert(op)) {
                work.add(op);
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i + 1 < work.size(); i++) {
                AbstractOperation a = work.get(i);
                AbstractOperation b = work.get(i + 1);
                if (cancels(a, b)) { // inverse-adjacent: both operations cancel
                    work.remove(i + 1);
                    work.remove(i);
                    changed = true;
                    break;
                }
                int j = nextSetOfTheSameSlot(work, i);
                AbstractOperation merged = j < 0 ? null : mergeSequential(a, work.get(j));
                if (merged != null) {
                    work.remove(j);
                    if (isInert(merged)) {
                        work.remove(i);
                    } else {
                        work.set(i, merged);
                    }
                    changed = true;
                    break;
                }
            }
        }
        return work;
    }

    /**
     * Whether {@code a} immediately followed by {@code b} is a net no-op on well-formed history: exact structural
     * inversion, {@code b} equals {@code a.reverse()}. This covers attributes, single references, moves, composites,
     * and — since {@code apply} removes positionally ({@link MultiReferenceOperation#removeBlockOrValues}) — a
     * multi-reference {@code add v@i} paired with its exact inverse {@code remove v@i}, even when {@code v} repeats
     * in the list.
     *
     * <p>There is deliberately <b>no</b> value-only, index-ignoring relaxation for multi-reference add/remove. The
     * change recorder records a remove at {@code indexOf(value)}, so an adjacent {@code add v} / {@code remove v}
     * with mismatched indices means the remove targeted an <i>earlier duplicate</i> occurrence, not the value just
     * added — a reorder, not a no-op. Collapsing that pair would silently drop a real change and let two replicas
     * diverge on a list with repeated values (the ordered-convergence defect the torture harness surfaced).
     */
    private static boolean cancels(AbstractOperation a, AbstractOperation b) {
        return b.equals(a.reverse());
    }

    /**
     * The index of the next set of {@code work.get(i)}'s slot, stepping over sets of other slots only; {@code -1} if
     * {@code work.get(i)} is not a set, or anything else comes first. On the neutral model an attribute or
     * single-reference set writes its own slot and nothing else, so sets of different slots commute and moving the
     * later set back to {@code i} keeps the sequence's meaning. Any other operation stops the step: a delete, a create
     * or a list edit can reach a slot it does not name.
     */
    private static int nextSetOfTheSameSlot(List<AbstractOperation> work, int i) {
        AbstractOperation a = work.get(i);
        if (!isSet(a)) {
            return -1;
        }
        FeatureOperation slot = (FeatureOperation) a;
        for (int j = i + 1; j < work.size(); j++) {
            AbstractOperation b = work.get(j);
            if (!isSet(b)) {
                return -1;
            }
            FeatureOperation other = (FeatureOperation) b;
            if (other.modelElementId().equals(slot.modelElementId()) && other.featureName().equals(slot.featureName())) {
                return j;
            }
        }
        return -1;
    }

    private static boolean isSet(AbstractOperation op) {
        return op instanceof AttributeOperation || op instanceof SingleReferenceOperation;
    }

    /**
     * Two sequential sets of the same feature on the same element — where the first's new value equals the
     * second's old value — collapse to a single {@code oldValue→newValue} set (spec §5.3: "set A→B then B→C
     * becomes A→C"). Handled for both attribute and single-reference sets; otherwise {@code null}.
     */
    private static AbstractOperation mergeSequential(AbstractOperation a, AbstractOperation b) {
        if (a instanceof AttributeOperation x && b instanceof AttributeOperation y
                && x.modelElementId().equals(y.modelElementId())
                && x.featureName().equals(y.featureName())
                && Objects.equals(x.newValue(), y.oldValue())) {
            return new AttributeOperation(x.modelElementId(), x.featureName(), x.oldValue(), y.newValue());
        }
        if (a instanceof SingleReferenceOperation x && b instanceof SingleReferenceOperation y
                && x.modelElementId().equals(y.modelElementId())
                && x.featureName().equals(y.featureName())
                && Objects.equals(x.newValue(), y.oldValue())) {
            return new SingleReferenceOperation(x.modelElementId(), x.featureName(),
                    x.bidirectional(), x.oppositeFeature(), x.oldValue(), y.newValue());
        }
        return null;
    }

    /**
     * An operation with no effect: a self-valued attribute or single-reference set, a move to the same index,
     * an empty multi-reference add/remove, a reparent that does not move anything, or an empty composite. The
     * {@link MReferenceMoveOperation} check precedes the {@link MultiReferenceOperation} one because a move is
     * a subclass of it.
     *
     * <h2>What this class does and does not do with a reparent</h2>
     * The inert case is caught below. Everything else about a reparent falls through every rule in this file
     * untouched — no pair reduction, no cancellation beyond the generic {@code b.equals(a.reverse())} that
     * {@link #cancels} already applies to any operation with a {@code reverse()}.
     *
     * <p>That pass-through is <b>safe rather than merely unimplemented</b>, which is the distinction worth
     * recording: this class only ever removes or combines operations it recognises, so an unrecognised one is
     * emitted verbatim and the sequence keeps its meaning. It is therefore not an instance of the
     * unaware-reader defect class that has bitten this branch seven times — those all produced a wrong or
     * missing <em>answer</em>; this produces a correct, unreduced one.
     *
     * <p>What is left on the table is a reduction, not a correctness fix: two consecutive reparents of one
     * child compose ({@code A->B} then {@code B->C} is {@code A->C}). Not implemented, because a composition
     * rule has to be right about indices and about the case where the intermediate parent is itself deleted in
     * the same package, and nothing currently needs the shorter sequence.
     */
    private static boolean isInert(AbstractOperation op) {
        if (op instanceof ReparentOperation r) {
            // Same container and same feature: the detach and the attach cancel, whatever the indices say,
            // because ReparentOperation.apply removes then re-inserts into the one list.
            return r.oldParent().equals(r.newParent()) && r.oldFeature().equals(r.newFeature())
                    && r.oldIndex() == r.newIndex();
        }
        if (op instanceof AttributeOperation a) {
            return Objects.equals(a.oldValue(), a.newValue());
        }
        if (op instanceof SingleReferenceOperation s) {
            return Objects.equals(s.oldValue(), s.newValue());
        }
        if (op instanceof MReferenceMoveOperation m) {
            return m.oldIndex() == m.newIndex();
        }
        if (op instanceof MultiReferenceOperation mr) {
            return mr.values().isEmpty();
        }
        if (op instanceof FeatureMapMoveOperation fm) {
            return fm.oldIndex() == fm.newIndex();
        }
        if (op instanceof CompositeOperation c) {
            return c.subOperations().isEmpty();
        }
        return false;
    }
}
