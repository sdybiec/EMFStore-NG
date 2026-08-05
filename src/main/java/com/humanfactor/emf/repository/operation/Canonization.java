package com.humanfactor.emf.repository.operation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Sequence-level canonization of operation lists (spec §5.3). Where {@link AbstractOperation#canonize()}
 * normalizes a <i>single</i> operation (a composite flattens one nesting level), this reduces a
 * <i>sequence</i>:
 *
 * <ul>
 *   <li><b>Inverse-adjacent annihilation</b> — an operation immediately followed by its own
 *       {@code reverse()} cancels to nothing. This is the shape an undo records (the change recorder flushes
 *       undo as an inverse composite), and also a create-then-delete of the same element (a delete is the
 *       reverse of the create).</li>
 *   <li><b>Sequential-set merge</b> — two attribute sets on the same element+feature where the first's new
 *       value feeds the second collapse: {@code A→B} then {@code B→C} becomes {@code A→C} (and a round trip
 *       {@code A→B} then {@code B→A} becomes inert and drops).</li>
 *   <li><b>Inert drop</b> — an operation that has become a no-op (a self-valued attribute set, an empty
 *       composite) is removed.</li>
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
        return reduce(canonized);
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
                if (b.equals(a.reverse())) { // inverse-adjacent: both operations cancel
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
     * Two attribute sets on the same element+feature where the first's new value equals the second's old value
     * collapse to a single {@code oldValue→newValue} set; otherwise {@code null} (not mergeable).
     */
    private static AbstractOperation mergeSequential(AbstractOperation a, AbstractOperation b) {
        if (a instanceof AttributeOperation x && b instanceof AttributeOperation y
                && x.modelElementId().equals(y.modelElementId())
                && x.featureName().equals(y.featureName())
                && Objects.equals(x.newValue(), y.oldValue())) {
            return new AttributeOperation(x.modelElementId(), x.featureName(), x.oldValue(), y.newValue());
        }
        return null;
    }

    /** An operation with no effect: a self-valued attribute set, or an empty composite. */
    private static boolean isInert(AbstractOperation op) {
        if (op instanceof AttributeOperation a) {
            return Objects.equals(a.oldValue(), a.newValue());
        }
        if (op instanceof CompositeOperation c) {
            return c.subOperations().isEmpty();
        }
        return false;
    }
}
