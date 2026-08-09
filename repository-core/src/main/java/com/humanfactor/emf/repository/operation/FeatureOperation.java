package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.Objects;

/**
 * An operation on a named feature (attribute or reference) of a single element
 * (spec §4.2).
 */
public abstract class FeatureOperation extends AbstractOperation {

    protected final ModelElementId elementId;
    protected final String featureName;

    protected FeatureOperation(ModelElementId elementId, String featureName) {
        this.elementId = Objects.requireNonNull(elementId, "elementId");
        this.featureName = Objects.requireNonNull(featureName, "featureName");
    }

    public String featureName() {
        return featureName;
    }

    @Override
    public ModelElementId modelElementId() {
        return elementId;
    }
}
