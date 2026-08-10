package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import java.util.List;

/** Operation fixtures for the sync view-model tests: primitive leaves and real {@link CompositeOperation}s. */
final class TestOps {

    private TestOps() {
    }

    static AbstractOperation leaf(String id) {
        return new Leaf(ModelElementId.fromString(id));
    }

    static AbstractOperation composite(AbstractOperation... children) {
        return new CompositeOperation(List.of(children));
    }

    /** A minimal primitive operation: no sub-operations, so it counts as a single leaf. */
    private static final class Leaf extends AbstractOperation {
        private final ModelElementId id;

        Leaf(ModelElementId id) {
            this.id = id;
        }

        @Override public void apply(Project project) { /* no-op fixture */ }
        @Override public AbstractOperation reverse() { return this; }
        @Override public ModelElementId modelElementId() { return id; }
    }
}
