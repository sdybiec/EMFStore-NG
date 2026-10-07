package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.ContainmentPolicy;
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
 * a {@link ContainmentPolicy} — which features hold a partition together — and the <b>fragmenting</b>
 * features whose targets start a <i>new</i> partition, it splits the model into disjoint
 * partitions: each fragment root plus everything reachable through non-fragmenting
 * containment, never crossing a fragmenting edge.
 *
 * <p><b>Fragmenting wins, here rather than in the caller.</b> A feature named as fragmenting is never
 * traversed as containment, even when the policy also calls it containment — which, for a metamodel-derived
 * policy, it always will, since only a containment reference may fragment at all. The adapter used to enforce
 * that by subtracting one name set from the other before construction; a caller that forgot would get a
 * fragment target pulled into its parent's partition as well, and partitions that overlap. Making the rule
 * structural means it cannot be forgotten, and the disjointness assertion in {@code TesseraMetamodelScanTest}
 * holds it to exactly that.
 */
public final class ContainmentFragmentingStrategy implements PartitioningStrategy {

    private final ContainmentPolicy containment;
    private final Set<String> fragmentingFeatures;

    public ContainmentFragmentingStrategy(ContainmentPolicy containment, Set<String> fragmentingFeatures) {
        this.containment = containment;
        this.fragmentingFeatures = Set.copyOf(fragmentingFeatures);
    }

    @Override
    public List<Partition> partition(Project project) {
        Set<ModelElementId> containedByAny = new LinkedHashSet<>();
        Set<ModelElementId> fragmentTargets = new LinkedHashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            for (String feature : element.allReferences().keySet()) {
                if (fragmentingFeatures.contains(feature)) {
                    containedByAny.addAll(element.references(feature));
                    fragmentTargets.addAll(element.references(feature));
                } else if (containment.isContainment(element.type(), feature)) {
                    containedByAny.addAll(element.references(feature));
                }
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
                for (String feature : element.allReferences().keySet()) { // non-fragmenting containment only
                    if (!fragmentingFeatures.contains(feature)
                            && containment.isContainment(element.type(), feature)) {
                        queue.addAll(element.references(feature));
                    }
                }
            }
            partitions.add(new Partition(root, members));
        }
        return partitions;
    }
}
