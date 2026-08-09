package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Default strategy (spec §14.4, §16): the whole project is a single partition. */
public final class NoPartitioningStrategy implements PartitioningStrategy {

    @Override
    public List<Partition> partition(Project project) {
        Set<ModelElementId> all = new LinkedHashSet<>();
        ModelElementId root = null;
        for (ModelElementId id : project.elementIds()) {
            if (root == null) {
                root = id;
            }
            all.add(id);
        }
        return root == null ? List.of() : List.of(new Partition(root, all));
    }
}
