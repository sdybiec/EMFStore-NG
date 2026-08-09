package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;

/**
 * Base for operations changing a reference feature (spec §4.2). Carries the
 * bidirectional flag and opposite-feature name so a concrete implementation can
 * maintain inverse references when required.
 */
public abstract class ReferenceOperation extends FeatureOperation {

    protected final boolean bidirectional;
    protected final String oppositeFeature;

    protected ReferenceOperation(ModelElementId elementId, String featureName,
                                 boolean bidirectional, String oppositeFeature) {
        super(elementId, featureName);
        this.bidirectional = bidirectional;
        this.oppositeFeature = oppositeFeature;
    }

    public boolean bidirectional() {
        return bidirectional;
    }

    public String oppositeFeature() {
        return oppositeFeature;
    }
}
