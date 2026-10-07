package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.ContainmentEdges;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Built-in constraint (spec §8.5): containment has no cycles — nothing contains itself, directly or through a
 * chain.
 *
 * <h2>The shape that produces one, and why no operation pair can see it</h2>
 * Two actors, each acting on a legal state: one moves {@code X} under {@code Y}, the other moves {@code Y} under
 * {@code X}. Each side alone is acyclic. The merge composes them and the result is a cycle, with no operation in
 * the package wrong and no <em>pair</em> of operations wrong either — which is precisely why grading operation
 * pairs cannot catch it and a check over materialized state can. It is the containment analogue of the
 * across-commits duplicate {@link KeyedUniquenessConstraint} was written for.
 *
 * <h2>There is no separate reachability constraint, and the reason is not that they are the same</h2>
 * "Every element is reachable from a root" is <b>implied</b> by acyclicity and does not imply it back, so
 * checking acyclicity already covers it and a second constraint would report a subset of these violations under
 * another name.
 *
 * <ul>
 *   <li><b>Acyclic ⟹ reachable.</b> Walk backwards from any element along incoming containment edges. No
 *       element can repeat (a repeat is a cycle), and the project is finite, so the walk halts at an element
 *       with no container — a root — which therefore reaches the element it started from.</li>
 *   <li><b>Reachable does not imply acyclic.</b> Root {@code R} contains {@code A}, {@code A} contains
 *       {@code B}, {@code B} contains {@code A}. Everything is reachable from {@code R}, and there is still a
 *       cycle. The cycle is hung off the root rather than isolated by it.</li>
 * </ul>
 *
 * <h2>What this does NOT catch: an element orphaned by a delete</h2>
 * Deleting a parent and leaving its children behind produces children with no incoming containment edge — which
 * makes them <b>roots</b>, and a root is legal. No invariant over a single state can distinguish "was never
 * contained" from "was contained until a moment ago"; that needs either a child→parent back-pointer in the data
 * (in which case the stale pointer is a dangling reference and
 * {@link ReferentialIntegrityConstraint} already reports it) or a comparison of two states, which
 * {@link IntegrityConstraint#check} is not given. A metamodel that forbids a type from being a root would make
 * it a state question again — and since ADR 0018 phase 3 the policy <em>does</em> carry facts about types, so
 * the reason this stays open is narrower than it used to be: {@link ContainmentPolicy} says which
 * {@code (type, feature)} pairs own, not which types may stand at a root, which is a different declaration
 * nothing in this model makes. Stated here because the gap is easy to assume closed once containment invariants
 * exist at all, and easier still now that the policy looks type-aware.
 *
 * <p>Inert under {@link ContainmentPolicy#defaults()}: no declared containment means no edges and no cycles.
 */
public final class ContainmentAcyclicConstraint implements IntegrityConstraint {

    private static final int UNVISITED = 0;
    private static final int ON_PATH = 1;
    private static final int DONE = 2;

    private final ContainmentPolicy policy;

    public ContainmentAcyclicConstraint(ContainmentPolicy policy) {
        this.policy = policy;
    }

    @Override
    public String name() {
        return "containment-acyclic";
    }

    @Override
    public List<IntegrityViolation> check(Project project) {
        Map<ModelElementId, List<ModelElementId>> children = new LinkedHashMap<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            List<ModelElementId> kids = new ArrayList<>();
            if (element != null) {
                for (ContainmentEdges.Edge edge : ContainmentEdges.outgoing(element, policy)) {
                    kids.add(edge.child());
                }
            }
            children.put(id, kids);
        }

        Map<ModelElementId, Integer> state = new LinkedHashMap<>();
        Set<String> reported = new LinkedHashSet<>();
        List<IntegrityViolation> violations = new ArrayList<>();

        // Iterative depth-first search: a containment chain can be as deep as the model, and a recursive walk
        // would trade a reported cycle for a StackOverflowError on exactly the pathological input this looks for.
        for (ModelElementId start : project.elementIds()) {
            if (state.getOrDefault(start, UNVISITED) != UNVISITED) {
                continue;
            }
            Deque<Integer> cursors = new ArrayDeque<>();
            List<ModelElementId> path = new ArrayList<>();
            path.add(start);
            cursors.push(0);
            state.put(start, ON_PATH);

            while (!path.isEmpty()) {
                ModelElementId current = path.get(path.size() - 1);
                List<ModelElementId> kids = children.getOrDefault(current, List.of());
                int cursor = cursors.pop();
                if (cursor < kids.size()) {
                    cursors.push(cursor + 1);
                    ModelElementId child = kids.get(cursor);
                    if (!children.containsKey(child)) {
                        continue; // dangling target — ReferentialIntegrityConstraint's concern, not ours
                    }
                    int childState = state.getOrDefault(child, UNVISITED);
                    if (childState == ON_PATH) {
                        record(violations, reported, path.subList(path.indexOf(child), path.size()));
                    } else if (childState == UNVISITED) {
                        state.put(child, ON_PATH);
                        path.add(child);
                        cursors.push(0);
                    }
                } else {
                    state.put(current, DONE);
                    path.remove(path.size() - 1);
                }
            }
        }
        return violations;
    }

    /**
     * Records one cycle, keyed on its element <em>set</em> so the same loop found from two starting points is
     * reported once. Two genuinely different cycles over the same elements are rare enough that collapsing them
     * is the better trade against a violation list that repeats itself.
     */
    private void record(List<IntegrityViolation> violations, Set<String> reported, List<ModelElementId> cycle) {
        Set<String> key = new TreeSet<>();
        for (ModelElementId id : cycle) {
            key.add(id.value());
        }
        if (!reported.add(String.join("\u0000", key))) {
            return;
        }
        List<String> names = new ArrayList<>();
        for (ModelElementId id : cycle) {
            names.add(id.toString());
        }
        names.add(cycle.get(0).toString()); // close the loop, so the message reads as one
        violations.add(new IntegrityViolation(name(),
                "containment cycle: " + String.join(" -> ", names),
                List.copyOf(cycle)));
    }
}
