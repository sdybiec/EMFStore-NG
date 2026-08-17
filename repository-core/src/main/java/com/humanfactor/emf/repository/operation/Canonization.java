package com.humanfactor.emf.repository.operation;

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
 *       reverse of the create). For a multi-reference add/remove the match is by value, not by the remove's
 *       index (which {@code apply} ignores), so a genuine add-then-undo still cancels — see {@link #cancels}.</li>
 *   <li><b>Sequential-set merge</b> — two sets of the same feature (attribute or single reference) on the same
 *       element where the first's new value feeds the second collapse: {@code A→B} then {@code B→C} becomes
 *       {@code A→C} (and a round trip {@code A→B} then {@code B→A} becomes inert and drops).</li>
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
                if (cd.isDelete()) {
                    if (!deleted.add(cd.modelElementId())) {
                        continue; // already deleted earlier in this sequence — a no-op, drop it
                    }
                } else {
                    deleted.remove(cd.modelElementId()); // re-created, so a later delete of it is valid again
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
                AbstractOperation merged = mergeSequential(a, b);
                if (merged != null) {
                    work.remove(i + 1);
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
     * Whether {@code a} immediately followed by {@code b} is a net no-op on well-formed history. The general
     * case is exact structural inversion ({@code b} equals {@code a.reverse()}), which covers attributes,
     * single references, moves, and composites.
     *
     * <p>Multi-reference add/remove needs one relaxation: applying a remove ignores its index
     * ({@code removeAll(values)}), so a remove's recorded index is metadata that may not match the add's. An
     * add of some values immediately followed by a remove of the <i>same</i> values therefore cancels
     * regardless of the remove's index — closing the gap where a structurally-exact {@code equals} would miss
     * an otherwise genuine undo. The reverse direction (remove then add) is <b>not</b> relaxed: re-adding must
     * restore the original position, so there the index is significant and exact inversion is required.
     */
    private static boolean cancels(AbstractOperation a, AbstractOperation b) {
        if (b.equals(a.reverse())) {
            return true;
        }
        if (isPlainMultiReference(a) && isPlainMultiReference(b)) {
            MultiReferenceOperation add = (MultiReferenceOperation) a;
            MultiReferenceOperation remove = (MultiReferenceOperation) b;
            return add.isAdd() && !remove.isAdd()
                    && add.modelElementId().equals(remove.modelElementId())
                    && add.featureName().equals(remove.featureName())
                    && add.values().equals(remove.values());
        }
        return false;
    }

    /** A plain multi-reference add/remove — excludes {@link MReferenceMoveOperation}, which is a move. */
    private static boolean isPlainMultiReference(AbstractOperation op) {
        return op instanceof MultiReferenceOperation && !(op instanceof MReferenceMoveOperation);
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
     * an empty multi-reference add/remove, or an empty composite. The {@link MReferenceMoveOperation} check
     * precedes the {@link MultiReferenceOperation} one because a move is a subclass of it.
     */
    private static boolean isInert(AbstractOperation op) {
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
