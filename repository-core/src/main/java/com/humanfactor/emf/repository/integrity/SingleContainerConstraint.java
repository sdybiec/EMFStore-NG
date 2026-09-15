package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.ContainmentEdges;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in constraint (spec §8.5): an element is contained <b>at most once</b>. Two parents cannot both own it,
 * and one parent cannot list it twice.
 *
 * <h2>Why the state can say otherwise, when EMF cannot</h2>
 * In EMF this invariant is enforced by construction — adding an object to a second containment feature
 * <em>moves</em> it, and the old parent silently loses it. The repository does not work on EMF objects; it works
 * on operations replayed into a {@link Project}, and a merge composes operations from two actors that were each
 * well-formed alone. Two actors moving one element into two different parents produce exactly this state, and
 * no single operation in the package is wrong. That is why it is a check over <b>materialized state</b> rather
 * than a rule over an operation pair — the same reason {@link KeyedUniquenessConstraint} exists beside the
 * merge-time keyed rule.
 *
 * <h2>Occurrences, not distinct parents</h2>
 * Counted per edge, so a child listed twice under one feature is a violation as surely as one owned by two
 * parents. That is the opposite of {@link KeyedUniquenessConstraint}, which deliberately counts distinct
 * elements only — there, the same element referenced twice is one book with one ISBN; here, it is one child
 * with two containers.
 *
 * <p>Edges are counted across all four edge-bearing structures (see {@link ContainmentEdges}), so a child
 * contained once by a reference and once by a feature-map entry is caught, which is the shape a walker reading
 * {@code allReferences()} alone would call clean.
 *
 * <p>Under {@link ContainmentPolicy#defaults()} no feature is containment, so there are no edges and this is
 * inert — a model with no declared containment cannot violate a containment invariant.
 */
public final class SingleContainerConstraint implements IntegrityConstraint {

    private final ContainmentPolicy policy;

    public SingleContainerConstraint(ContainmentPolicy policy) {
        this.policy = policy;
    }

    @Override
    public String name() {
        return "single-container";
    }

    @Override
    public List<IntegrityViolation> check(Project project) {
        Map<ModelElementId, List<ContainmentEdges.Edge>> containersOf = new LinkedHashMap<>();
        for (ContainmentEdges.Edge edge : ContainmentEdges.all(project, policy)) {
            containersOf.computeIfAbsent(edge.child(), c -> new ArrayList<>()).add(edge);
        }

        List<IntegrityViolation> violations = new ArrayList<>();
        containersOf.forEach((child, edges) -> {
            if (edges.size() <= 1) {
                return;
            }
            List<String> described = new ArrayList<>();
            List<ModelElementId> involved = new ArrayList<>();
            involved.add(child);
            for (ContainmentEdges.Edge edge : edges) {
                described.add(edge.describe());
                if (!involved.contains(edge.parent())) {
                    involved.add(edge.parent());
                }
            }
            violations.add(new IntegrityViolation(name(),
                    "element " + child + " is contained " + edges.size() + " times: "
                            + String.join(", ", described),
                    involved));
        });
        return violations;
    }
}
