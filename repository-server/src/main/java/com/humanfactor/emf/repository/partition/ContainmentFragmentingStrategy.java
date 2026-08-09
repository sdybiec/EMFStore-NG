package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A worked partitioning example (the Tessera algorithm in miniature, spec §14.4). Given
 * the containment features that hold a partition together and the <b>fragmenting</b>
 * features whose targets start a <i>new</i> partition, it splits the model into disjoint
 * partitions: each fragment root plus everything reachable through non-fragmenting
 * containment, never crossing a fragmenting edge.
 */
public final class ContainmentFragmentingStrategy implements PartitioningStrategy {

    private final Set<String> containmentFeatures;
    private final Set<String> fragmentingFeatures;

    public ContainmentFragmentingStrategy(Set<String> containmentFeatures, Set<String> fragmentingFeatures) {
        this.containmentFeatures = Set.copyOf(containmentFeatures);
        this.fragmentingFeatures = Set.copyOf(fragmentingFeatures);
    }

    @Override
    public List<Partition> partition(Project project) {
        Set<ModelElementId> containedByAny = new LinkedHashSet<>();
        Set<ModelElementId> fragmentTargets = new LinkedHashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            for (String feature : containmentFeatures) {
                containedByAny.addAll(element.references(feature));
            }
            for (String feature : fragmentingFeatures) {
                containedByAny.addAll(element.references(feature));
                fragmentTargets.addAll(element.references(feature));
            }
        }

        // Fragment roots: top-level elements (contained by nobody) and fragmenting targets.
        Set<ModelElementId> roots = new LinkedHashSet<>(fragmentTargets);
        for (ModelElementId id : project.elementIds()) {
            if (!containedByAny.contains(id)) {
                roots.add(id);
            }
        }

        List<Partition> partitions = new ArrayList<>();
        for (ModelElementId root : roots) {
            Set<ModelElementId> members = new LinkedHashSet<>();
            Deque<ModelElementId> queue = new ArrayDeque<>();
            queue.add(root);
            while (!queue.isEmpty()) {
                ModelElementId id = queue.poll();
                if (!members.add(id) || project.element(id) == null) {
                    continue;
                }
                ModelElement element = project.element(id);
                for (String feature : containmentFeatures) { // stay within non-fragmenting containment
                    queue.addAll(element.references(feature));
                }
            }
            partitions.add(new Partition(root, members));
        }
        return partitions;
    }
}
