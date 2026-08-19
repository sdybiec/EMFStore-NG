package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Adds ({@code isAdd == true}) or removes ({@code isAdd == false}) one or more datatype values at
 * {@code index} of a many-valued attribute (spec §4.2) — the datatype analogue of
 * {@link MultiReferenceOperation}. Values are storable datatype scalars (strings, boxed primitives, enum
 * names, custom-datatype factory strings), not element ids.
 *
 * <p>The reverse of an add is a remove of the same values at the same index, and vice versa — so cancellation
 * restores the original ordered list. {@link #apply(Project)} is a robust no-op when the element does not exist.
 *
 * <p>{@link #unique() Uniqueness} is a per-feature property mirroring EMF's {@code EAttribute.isUnique()}: a unique
 * multi-valued attribute is a <b>set</b> (no duplicate values), a non-unique one a <b>bag</b> (duplicates allowed).
 * Unlike a reference — every EMF {@code EReference} is unique, so {@link MultiReferenceOperation} defaults it {@code
 * true} — an attribute is a bag <b>by default</b> ({@code unique == false}); a schema (a Rubric attribute, an
 * {@code EAttribute} with {@code isUnique}) opts a feature into set semantics. The flag is metadata read only by the
 * merge's re-record ({@code MergeRerecord}): for a unique attribute a synthesized add of an already-present value is
 * trimmed, so concurrent identical adds converge to one occurrence (set-union) rather than a duplicate; a non-unique
 * attribute keeps every value. {@link #apply} is literal and index-faithful regardless — the flag never changes a
 * well-formed operation's forward/reverse effect, so the operation stays a clean invertible primitive.
 */
public class MultiAttributeOperation extends FeatureOperation {

    private static final long serialVersionUID = 1L;

    protected final boolean isAdd;
    protected final int index;
    protected final List<Object> values;
    /** Whether the attribute is unique (a set, no duplicate values); {@code false} (a bag) by default. */
    protected final boolean unique;

    public MultiAttributeOperation(ModelElementId elementId, String featureName,
                                   boolean isAdd, int index, List<Object> values) {
        this(elementId, featureName, isAdd, index, values, false);
    }

    public MultiAttributeOperation(ModelElementId elementId, String featureName,
                                   boolean isAdd, int index, List<Object> values, boolean unique) {
        super(elementId, featureName);
        this.isAdd = isAdd;
        this.index = index;
        this.values = new ArrayList<>(values); // datatype values may be null; List.copyOf would reject them
        this.unique = unique;
    }

    public boolean isAdd() {
        return isAdd;
    }

    public int index() {
        return index;
    }

    public List<Object> values() {
        return values;
    }

    /** Whether the attribute is unique (a set, no duplicate values); {@code false} (a bag) by default. */
    public boolean unique() {
        return unique;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<Object> list = element.attributeValues(featureName);
        int i = Math.min(Math.max(index, 0), list.size());
        if (isAdd) {
            list.addAll(i, values);
        } else {
            // Index-precise when the block at index matches (the reverse-of-add case, faithful even with duplicate
            // values, so merge converges); value-based fallback otherwise. See MultiReferenceOperation.
            MultiReferenceOperation.removeBlockOrValues(list, i, values);
        }
    }

    @Override
    public MultiAttributeOperation reverse() {
        return new MultiAttributeOperation(elementId, featureName, !isAdd, index, values, unique);
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        MultiAttributeOperation m = (MultiAttributeOperation) o;
        // {@code unique} is excluded from identity for the same reason as MultiReferenceOperation: it is per-feature
        // metadata that always agrees between two operations on the same feature, so it never distinguishes genuinely
        // different operations, and excluding it keeps equality stable across legacy-serialized operations that predate
        // the field. Cancellation/canonization lean on equality and care only about value/index, not uniqueness.
        return m.isAdd == isAdd
                && m.index == index
                && m.elementId.equals(elementId)
                && m.featureName.equals(featureName)
                && m.values.equals(values);
    }

    @Override
    public int hashCode() {
        return Objects.hash(getClass(), elementId, featureName, isAdd, index, values);
    }

    @Override
    public String toString() {
        return "MultiAttr(" + elementId + ", " + featureName + ", "
                + (isAdd ? "add" : "remove") + " " + values + " @" + index + ")";
    }

    static List<Object> single(Object value) {
        List<Object> l = new ArrayList<>(1);
        l.add(value);
        return l;
    }
}
