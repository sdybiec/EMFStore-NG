package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Sets a single-valued reference from {@code oldValue} to {@code newValue}
 * (spec §4.2). A {@code null} value means the reference is unset.
 */
public final class SingleReferenceOperation extends ReferenceOperation {

    // Pinned to the original auto-computed value so the persisted binary format survives method additions.
    private static final long serialVersionUID = 2323399325018417557L;

    private final ModelElementId oldValue;
    private final ModelElementId newValue;

    public SingleReferenceOperation(ModelElementId elementId, String featureName,
                                    ModelElementId oldValue, ModelElementId newValue) {
        this(elementId, featureName, false, null, oldValue, newValue);
    }

    public SingleReferenceOperation(ModelElementId elementId, String featureName,
                                    boolean bidirectional, String oppositeFeature,
                                    ModelElementId oldValue, ModelElementId newValue) {
        super(elementId, featureName, bidirectional, oppositeFeature);
        this.oldValue = oldValue;
        this.newValue = newValue;
    }

    public ModelElementId oldValue() {
        return oldValue;
    }

    public ModelElementId newValue() {
        return newValue;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<ModelElementId> ref = element.references(featureName);
        ref.clear();
        if (newValue != null) {
            ref.add(newValue);
        }
    }

    @Override
    public Set<ModelElementId> involvedModelElements() {
        Set<ModelElementId> ids = super.involvedModelElements();
        if (oldValue != null) {
            ids.add(oldValue);
        }
        if (newValue != null) {
            ids.add(newValue);
        }
        return ids;
    }

    @Override
    public SingleReferenceOperation reverse() {
        return new SingleReferenceOperation(
                elementId, featureName, bidirectional, oppositeFeature, newValue, oldValue);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SingleReferenceOperation s
                && s.elementId.equals(elementId)
                && s.featureName.equals(featureName)
                && Objects.equals(s.oldValue, oldValue)
                && Objects.equals(s.newValue, newValue);
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementId, featureName, oldValue, newValue);
    }

    @Override
    public String toString() {
        return "SingleRef(" + elementId + ", " + featureName + ": " + oldValue + "→" + newValue + ")";
    }
}
