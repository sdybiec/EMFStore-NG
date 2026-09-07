package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Groups related sub-operations into one semantic unit, e.g. a refactoring (spec §4.2).
 * A composite is atomic for conflict detection and merging.
 *
 * <p>Apply runs the sub-operations in order; reverse runs the reversed sub-operations
 * in reverse order, so {@code composite.reverse()} cancels {@code composite}.
 */
public final class CompositeOperation extends AbstractOperation {

    /**
     * Pinned to the value the JVM had been computing for this class, so every operation already persisted keeps
     * decoding and the next method added here does not silently invalidate it.
     *
     * <p>Found by sweeping the durable taxonomy after {@code FeatureOperation}, {@code ReferenceOperation} and
     * {@code CreateDeleteOperation} broke the legacy golden blob for exactly this reason: with no declared
     * identity, a class's wire identity is a hash over its own member signatures, and adding a method changes it.
     * The value is the one that was already in force, recovered rather than chosen, so pinning it changes nothing
     * on the wire today and removes the trapdoor for good.
     */
    private static final long serialVersionUID = -7904320497832924275L;

    private final List<AbstractOperation> subOperations;
    private final ModelElementId modelElementId;
    private final String label;

    public CompositeOperation(List<AbstractOperation> subOperations) {
        this(subOperations, null, null);
    }

    public CompositeOperation(List<AbstractOperation> subOperations, ModelElementId representative) {
        this(subOperations, representative, null);
    }

    public CompositeOperation(List<AbstractOperation> subOperations, ModelElementId representative, String label) {
        this.subOperations = List.copyOf(subOperations);
        this.modelElementId = representative != null
                ? representative
                : (this.subOperations.isEmpty() ? null : this.subOperations.get(0).modelElementId());
        this.label = label;
    }

    /**
     * What the user did, in their words — the EMF command's label, or {@code null} for a grouping no command named.
     *
     * <h2>Why the group needs a name at all</h2>
     * A composite says these operations belong together; it could not say what they were. In a history view that
     * is the difference between "3 operations" and "Delete Book", and after a round trip through the server it is
     * the only surviving trace that a command happened — the sub-operations describe the model's change, never the
     * intent behind it. EMFStore carries the same thing as {@code compositeName}, taken from
     * {@code Command.getLabel()}.
     *
     * <p>Nullable on purpose, and null is not an absence to paper over: operations grouped by
     * {@code beginComposite}/{@code endComposite}, or replayed from a version committed before this field existed,
     * genuinely have no command behind them. A synthesized stand-in would be a worse answer than no answer.
     */
    public String label() {
        return label;
    }

    @Override
    public List<AbstractOperation> subOperations() {
        return subOperations;
    }

    /** All sub-operations, flattening nested composites (spec {@code subOps*}). */
    public List<AbstractOperation> subOperationsStar() {
        List<AbstractOperation> out = new ArrayList<>();
        for (AbstractOperation op : subOperations) {
            if (op instanceof CompositeOperation c) {
                out.addAll(c.subOperationsStar());
            } else {
                out.add(op);
            }
        }
        return out;
    }

    @Override
    public ModelElementId modelElementId() {
        return modelElementId;
    }

    @Override
    public void apply(Project project) {
        for (AbstractOperation op : subOperations) {
            op.apply(project);
        }
    }

    @Override
    public CompositeOperation reverse() {
        List<AbstractOperation> reversed = new ArrayList<>(subOperations.size());
        for (int i = subOperations.size() - 1; i >= 0; i--) {
            reversed.add(subOperations.get(i).reverse());
        }
        return new CompositeOperation(reversed, modelElementId, label);
    }

    /**
     * Canonizes each sub-operation, flattens one level of nested composites, then reduces the resulting
     * sequence — inverse-adjacent pairs annihilate and sequential attribute sets merge (spec §5.3, via
     * {@link Canonization#reduce}). A composite whose sub-operations all cancel collapses to an empty composite.
     */
    @Override
    public AbstractOperation canonize() {
        List<AbstractOperation> out = new ArrayList<>();
        for (AbstractOperation op : subOperations) {
            AbstractOperation c = op.canonize();
            if (c instanceof CompositeOperation cc) {
                out.addAll(cc.subOperations());
            } else {
                out.add(c);
            }
        }
        return new CompositeOperation(Canonization.reduce(out), modelElementId, label);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CompositeOperation c
                && c.subOperations.equals(subOperations)
                && Objects.equals(c.modelElementId, modelElementId)
                && Objects.equals(c.label, label);
    }

    @Override
    public int hashCode() {
        return Objects.hash(subOperations, modelElementId, label);
    }

    @Override
    public String toString() {
        return (label == null ? "Composite" : "Composite(" + label + ")") + subOperations;
    }
}
