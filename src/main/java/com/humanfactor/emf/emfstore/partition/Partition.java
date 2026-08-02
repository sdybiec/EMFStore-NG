package com.humanfactor.emf.emfstore.partition;

import com.humanfactor.emf.emfstore.model.ModelElementId;

import java.util.Set;

/**
 * A disjoint, containment-based fragment of a model (spec §14.4): a fragment root and the
 * elements belonging to its partition.
 */
public record Partition(ModelElementId root, Set<ModelElementId> members) {

    public Partition {
        members = Set.copyOf(members);
    }
}
