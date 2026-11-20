package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.ContainmentEdges;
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
import java.util.function.BiPredicate;

/**
 * A worked partitioning example (the Tessera algorithm in miniature, spec §14.4). Given
 * a {@link ContainmentPolicy} — which features hold a partition together — and the <b>fragmenting</b>
 * features whose targets start a <i>new</i> partition, it splits the model into disjoint
 * partitions: each fragment root plus everything reachable through non-fragmenting
 * containment, never crossing a fragmenting edge.
 *
 * <h2>It reads without promoting, which is the whole point of partitioning a lazy project</h2>
 *
 * <p>Every element it touches comes through {@link Project#elementForReading}, never
 * {@code element(id)}. Against a {@code BlobBackedProject} the promoting accessor keeps what it
 * decodes, so a loop over {@code elementIds()} calling it materialises the whole project and leaves
 * it holding its blob <em>and</em> a full overlay — strictly worse than the eager project the lazy
 * path exists to avoid. This class walks every id twice over, so it is the worst possible place to
 * make that mistake, and it made it until this paragraph was written:
 * {@code WhoLeavesALazyProjectLazyTest} pinned it as a loaded gun with no proven caller.
 *
 * <p><b>The caller it was waiting for is partition-scoped reading itself.</b> A client that asks for
 * one partition rather than a whole project has to have the partitions computed on a project the
 * server has not materialised — otherwise the answer costs exactly what it was meant to save. So the
 * reading accessor is not an optimisation here; it is the precondition for the feature this class
 * exists to serve.
 *
 * <p>{@code elementForReading}'s contract is that the caller does not retain or mutate what it is
 * handed, and this one satisfies it by construction: it reads a feature name set, reads the ids a
 * feature points at, copies those ids into its own sets, and keeps no element at all. What it builds
 * is a {@link Partition} of ids.
 *
 * <p><b>It walks every structure that can hold a child, through {@link ContainmentEdges}.</b> It used to read
 * {@code allReferences()} alone, so an element held through a feature map ({@code Library.books}, whose
 * {@code borrowedBooks} member contains) or a keyed map was contained by nothing here: every borrowed book was a
 * partition root of its own, while the integrity checks and the delete cascade, which use the shared walk, said the
 * library owned it. A partitioning that disagrees with the containment the rest of the system sees is not a
 * partitioning of the model. Assignments stored under the old walk are told apart by
 * {@code CurrentPartitioning.WALK}, so a reader treats them as stale rather than serving them as current.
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

    /**
     * The edges that cut: a fragmenting feature, whether or not the policy also calls it containment. A
     * feature-map entry cuts when its group or its member is fragmenting ({@link ContainmentEdges} asks both).
     */
    private final ContainmentPolicy cuts;
    /** The edges that hold a partition together: containment that does not cut. */
    private final ContainmentPolicy holds;

    public ContainmentFragmentingStrategy(ContainmentPolicy containment, Set<String> fragmentingFeatures) {
        Set<String> fragmenting = Set.copyOf(fragmentingFeatures);
        this.cuts = policy((type, feature) -> fragmenting.contains(feature));
        this.holds = policy((type, feature) -> !fragmenting.contains(feature)
                && containment.isContainment(type, feature)); // a null type is the policy's to collapse
    }

    @Override
    public List<Partition> partition(Project project) {
        Set<ModelElementId> containedByAny = new LinkedHashSet<>();
        Set<ModelElementId> fragmentTargets = new LinkedHashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.elementForReading(id);
            if (element == null) {
                continue;
            }
            for (ContainmentEdges.Edge edge : ContainmentEdges.outgoing(element, cuts)) {
                containedByAny.add(edge.child());
                fragmentTargets.add(edge.child());
            }
            for (ContainmentEdges.Edge edge : ContainmentEdges.outgoing(element, holds)) {
                containedByAny.add(edge.child());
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
                if (!members.add(id)) {
                    continue;
                }
                // Added to members first and only then looked up, which is the behaviour this
                // replaced rather than a new choice: an id a fragmenting feature points at but the
                // project does not hold stays a member of its partition, so a dangling reference
                // does not silently shrink the partition it belongs to.
                ModelElement element = project.elementForReading(id);
                if (element == null) {
                    continue;
                }
                for (ContainmentEdges.Edge edge : ContainmentEdges.outgoing(element, holds)) {
                    queue.add(edge.child()); // non-fragmenting containment only
                }
            }
            partitions.add(new Partition(root, members));
        }
        return partitions;
    }

    /** A policy answering {@code rule} for both forms of the question; the one-name form asks it with no type. */
    private static ContainmentPolicy policy(BiPredicate<String, String> rule) {
        return new ContainmentPolicy() {
            @Override
            public boolean isContainment(String feature) {
                return rule.test(null, feature);
            }

            @Override
            public boolean isContainment(String type, String feature) {
                return rule.test(type, feature);
            }
        };
    }
}
