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
    private static final long serialVersionUID = -4563266870966391947L;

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
