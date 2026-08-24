package com.humanfactor.emf.repository.web.proto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A composite of primitive operations — flattened by {@link ReservationIndex#flatten(Operation)}. */
public final class CompositeOperation implements Operation {

    private final ModelElementId owner;
    private final List<Operation> subOperations;

    public CompositeOperation(ModelElementId owner, List<Operation> subOperations) {
        this.owner = owner;
        this.subOperations = Collections.unmodifiableList(new ArrayList<Operation>(subOperations));
    }

    @Override
    public ModelElementId modelElementId() {
        return owner;
    }

    /** The flattened primitive operations (the prototype's composites are one level deep). */
    public List<Operation> subOperationsStar() {
        return subOperations;
    }
}
