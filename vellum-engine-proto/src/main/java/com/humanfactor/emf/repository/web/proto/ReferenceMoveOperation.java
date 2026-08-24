package com.humanfactor.emf.repository.web.proto;

/**
 * Reorders a reference within its owner. A move leaves the opposite endpoint unchanged, so the opposite-reservation
 * logic skips it — it exists here so that pattern-match site has a real negative case to exclude.
 */
public final class ReferenceMoveOperation implements ReferenceOperation {

    private final ModelElementId owner;
    private final String oppositeFeature;
    private final boolean bidirectional;

    public ReferenceMoveOperation(ModelElementId owner, String oppositeFeature, boolean bidirectional) {
        this.owner = owner;
        this.oppositeFeature = oppositeFeature;
        this.bidirectional = bidirectional;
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
}
