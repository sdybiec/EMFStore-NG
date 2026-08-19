package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Objects;

/**
 * Moves a referenced element from {@code oldIndex} to {@code newIndex} in an ordered
 * multi-valued reference (spec §4.2). The reverse moves it back.
 */
public final class MReferenceMoveOperation extends MultiReferenceOperation {

    private final int oldIndex;
    private final int newIndex;
    private final ModelElementId value;

    public MReferenceMoveOperation(ModelElementId elementId, String featureName,
                                   ModelElementId value, int oldIndex, int newIndex) {
        super(elementId, featureName, false, oldIndex, single(value));
        this.value = value;
        this.oldIndex = oldIndex;
        this.newIndex = newIndex;
    }

    public int oldIndex() {
        return oldIndex;
    }

    public int newIndex() {
        return newIndex;
    }

    public ModelElementId value() {
        return value;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<ModelElementId> ref = element.references(featureName);
        if (!removeAtIndexOrValue(ref, oldIndex, value)) {
            return; // zero effect if the value is not present
        }
        int i = Math.min(Math.max(newIndex, 0), ref.size());
        ref.add(i, value);
    }

    @Override
    public MReferenceMoveOperation reverse() {
        return new MReferenceMoveOperation(elementId, featureName, value, newIndex, oldIndex);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof MReferenceMoveOperation m
                && m.elementId.equals(elementId)
                && m.featureName.equals(featureName)
                && m.value.equals(value)
                && m.oldIndex == oldIndex
                && m.newIndex == newIndex;
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementId, featureName, value, oldIndex, newIndex);
    }

    @Override
    public String toString() {
        return "MoveRef(" + elementId + ", " + featureName + ", " + value
                + ": " + oldIndex + "→" + newIndex + ")";
    }
}
