package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.Objects;

/**
 * Changes the value of an attribute feature from {@code oldValue} to {@code newValue}
 * (spec §4.2).
 */
public final class AttributeOperation extends FeatureOperation {

    private final Object oldValue;
    private final Object newValue;

    public AttributeOperation(ModelElementId elementId, String featureName,
                              Object oldValue, Object newValue) {
        super(elementId, featureName);
        this.oldValue = oldValue;
        this.newValue = newValue;
    }

    public Object oldValue() {
        return oldValue;
    }

    public Object newValue() {
        return newValue;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element != null) {
            element.setAttribute(featureName, newValue);
        }
    }

    @Override
    public AttributeOperation reverse() {
        return new AttributeOperation(elementId, featureName, newValue, oldValue);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof AttributeOperation a
                && a.elementId.equals(elementId)
                && a.featureName.equals(featureName)
                && Objects.equals(a.oldValue, oldValue)
                && Objects.equals(a.newValue, newValue);
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementId, featureName, oldValue, newValue);
    }

    @Override
    public String toString() {
        return "Attr(" + elementId + ", " + featureName + ": " + oldValue + "→" + newValue + ")";
    }
}
