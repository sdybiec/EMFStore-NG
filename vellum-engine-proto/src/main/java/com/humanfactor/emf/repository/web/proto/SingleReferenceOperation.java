package com.humanfactor.emf.repository.web.proto;

/** Sets a single-valued reference from {@link #oldValue()} to {@link #newValue()} (either may be null). */
public final class SingleReferenceOperation implements ReferenceOperation {

    private final ModelElementId owner;
    private final String oppositeFeature;
    private final boolean bidirectional;
    private final ModelElementId newValue;
    private final ModelElementId oldValue;

    public SingleReferenceOperation(
            ModelElementId owner,
            String oppositeFeature,
            boolean bidirectional,
            ModelElementId newValue,
            ModelElementId oldValue) {
        this.owner = owner;
        this.oppositeFeature = oppositeFeature;
        this.bidirectional = bidirectional;
        this.newValue = newValue;
        this.oldValue = oldValue;
    }

    @Override
    public ModelElementId modelElementId() {
        return owner;
    }

    @Override
    public boolean bidirectional() {
        return bidirectional;
    }

    @Override
    public String oppositeFeature() {
        return oppositeFeature;
    }

    public ModelElementId newValue() {
        return newValue;
    }

    public ModelElementId oldValue() {
        return oldValue;
    }
}
