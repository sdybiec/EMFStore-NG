package com.humanfactor.emf.repository.web.proto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Adds or removes several values on a multi-valued reference. */
public final class MultiReferenceOperation implements ReferenceOperation {

    private final ModelElementId owner;
    private final String oppositeFeature;
    private final boolean bidirectional;
    private final boolean add;
    private final List<ModelElementId> values;

    public MultiReferenceOperation(
            ModelElementId owner,
            String oppositeFeature,
            boolean bidirectional,
            boolean add,
            List<ModelElementId> values) {
        this.owner = owner;
        this.oppositeFeature = oppositeFeature;
        this.bidirectional = bidirectional;
        this.add = add;
        this.values = Collections.unmodifiableList(new ArrayList<ModelElementId>(values));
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

    public boolean isAdd() {
        return add;
    }

    public List<ModelElementId> values() {
        return values;
    }
}
