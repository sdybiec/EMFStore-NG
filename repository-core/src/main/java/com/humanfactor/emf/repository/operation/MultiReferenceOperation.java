package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Adds ({@code isAdd == true}) or removes ({@code isAdd == false}) one or more
 * referenced elements at {@code index} in a multi-valued reference (spec §4.2).
 *
 * <p>The reverse of an add is a remove of the same values at the same index, and
 * vice versa — so cancellation restores the original ordered list.
 */
public class MultiReferenceOperation extends ReferenceOperation {

    // Pinned to the original auto-computed value so the persisted binary format survives method additions.
    private static final long serialVersionUID = 3584582241061204727L;

    protected final boolean isAdd;
    protected final int index;
    protected final List<ModelElementId> values;

    public MultiReferenceOperation(ModelElementId elementId, String featureName,
                                   boolean isAdd, int index, List<ModelElementId> values) {
        this(elementId, featureName, false, null, isAdd, index, values);
    }

    public MultiReferenceOperation(ModelElementId elementId, String featureName,
                                   boolean bidirectional, String oppositeFeature,
                                   boolean isAdd, int index, List<ModelElementId> values) {
        super(elementId, featureName, bidirectional, oppositeFeature);
        this.isAdd = isAdd;
        this.index = index;
        this.values = List.copyOf(values);
    }

    public boolean isAdd() {
        return isAdd;
    }

    public int index() {
        return index;
    }

    public List<ModelElementId> values() {
        return values;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<ModelElementId> ref = element.references(featureName);
        if (isAdd) {
            int i = Math.min(Math.max(index, 0), ref.size());
            ref.addAll(i, values);
        } else {
            ref.removeAll(values);
        }
    }

    @Override
    public MultiReferenceOperation reverse() {
        return new MultiReferenceOperation(
                elementId, featureName, bidirectional, oppositeFeature, !isAdd, index, values);
    }

    @Override
    public Set<ModelElementId> involvedModelElements() {
        Set<ModelElementId> ids = super.involvedModelElements();
        ids.addAll(values); // the referenced elements added/removed/moved (the move subclass reuses values)
        return ids;
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        MultiReferenceOperation m = (MultiReferenceOperation) o;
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
        return "MultiRef(" + elementId + ", " + featureName + ", "
                + (isAdd ? "add" : "remove") + " " + values + " @" + index + ")";
    }

    static List<ModelElementId> single(ModelElementId value) {
        List<ModelElementId> l = new ArrayList<>(1);
        l.add(value);
        return l;
    }
}
