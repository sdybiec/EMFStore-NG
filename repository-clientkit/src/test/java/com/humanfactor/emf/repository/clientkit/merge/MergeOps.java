package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/** Fixtures for the merge view-model tests: primitive leaves and hand-built {@link Decision}s. */
final class MergeOps {

    private MergeOps() {
    }

    static AbstractOperation leaf(String id) {
        return new Leaf(ModelElementId.fromString(id));
    }

    /** A decision where the local side is one leaf and the incoming side another. */
    static Decision decision(String localId, String incomingId) {
        return new Decision(List.of(leaf(localId)), List.of(leaf(incomingId)));
    }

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
