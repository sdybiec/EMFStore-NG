package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Objects;

/**
 * Moves a datatype value from {@code oldIndex} to {@code newIndex} in an ordered many-valued attribute
 * (spec §4.2) — the datatype analogue of {@link MReferenceMoveOperation}. The reverse moves it back.
 */
public final class MAttributeMoveOperation extends MultiAttributeOperation {

    private static final long serialVersionUID = 1L;

    private final int oldIndex;
    private final int newIndex;
    private final Object value;

    public MAttributeMoveOperation(ModelElementId elementId, String featureName,
                                   Object value, int oldIndex, int newIndex) {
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

    public Object value() {
        return value;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<Object> list = element.attributeValues(featureName);
        if (!MultiReferenceOperation.removeAtIndexOrValue(list, oldIndex, value)) {
            return; // zero effect if the value is not present
        }
        int i = Math.min(Math.max(newIndex, 0), list.size());
        list.add(i, value);
    }

    @Override
    public MAttributeMoveOperation reverse() {
        return new MAttributeMoveOperation(elementId, featureName, value, newIndex, oldIndex);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof MAttributeMoveOperation m
                && m.elementId.equals(elementId)
                && m.featureName.equals(featureName)
                && Objects.equals(m.value, value)
                && m.oldIndex == oldIndex
                && m.newIndex == newIndex;
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementId, featureName, value, oldIndex, newIndex);
    }

    @Override
    public String toString() {
        return "MoveAttr(" + elementId + ", " + featureName + ", " + value
                + ": " + oldIndex + "→" + newIndex + ")";
    }
}
