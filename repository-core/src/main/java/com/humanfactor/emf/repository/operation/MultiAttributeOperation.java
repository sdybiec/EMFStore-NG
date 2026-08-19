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
 */
public class MultiAttributeOperation extends FeatureOperation {

    private static final long serialVersionUID = 1L;

    protected final boolean isAdd;
    protected final int index;
    protected final List<Object> values;

    public MultiAttributeOperation(ModelElementId elementId, String featureName,
                                   boolean isAdd, int index, List<Object> values) {
        super(elementId, featureName);
        this.isAdd = isAdd;
        this.index = index;
        this.values = new ArrayList<>(values); // datatype values may be null; List.copyOf would reject them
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
        return new MultiAttributeOperation(elementId, featureName, !isAdd, index, values);
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        MultiAttributeOperation m = (MultiAttributeOperation) o;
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
