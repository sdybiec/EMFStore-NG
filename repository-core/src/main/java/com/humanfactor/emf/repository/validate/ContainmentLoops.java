package com.humanfactor.emf.repository.validate;

import com.humanfactor.emf.repository.model.ContainmentFacts;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Moves in a commit that leave an element inside itself: a containment loop, such as X under Y and Y under X.
 *
 * <h2>Why the server refuses one</h2>
 * Two users each moving one item under the other act legally; a merge that knows no containment composes the loop
 * and commits it. The elements in it have no root: no resource reaches them, a walk of their contents never ends, and
 * a live EMF model cannot hold them, so a desktop replica and head part. The merge drops such a move when it knows the
 * containment (a live model, or the schema since {@code Merger#withContainment}), but an older client, a client
 * without the schema, or a commit written by hand still reaches the server with one. So the server refuses it, on
 * every project with a schema and whatever its conformance policy, as it refuses a write to a feature the class does
 * not store, and for the same reason: it makes replicas disagree, not only head wrong (decided 2026-12-16, overturning
 * the decision of 2026-09-17 that a merged head may hold a cycle and the server only reports it).
 *
 * <h2>What it reads, and what it costs</h2>
 * Only a commit that moves something can close a loop, so {@link #movesAnything} is asked first and costs a walk of
 * the change package. One that does is judged on the state it produces: one pass over that state builds each element's
 * container from the schema's containment features, and each move then walks up from its new parent. A loop already
 * at the base, which no move in this commit touches, is not this commit's and is not reported.
 */
public final class ContainmentLoops {

    /** The violation code, so a client can tell this refusal from the others. */
    public static final String CODE = "containment-cycle";

    private ContainmentLoops() {
    }

    /** Whether {@code operations} move any element: the only commits that can close a loop. */
    public static boolean movesAnything(List<AbstractOperation> operations) {
        for (AbstractOperation op : operations) {
            if (op instanceof ReparentOperation) {
                return true;
            }
            if (op instanceof CompositeOperation composite && movesAnything(composite.subOperations())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The moves in {@code operations} that leave their element inside itself in {@code resulting}, the state the
     * operations produce, by the containment {@code facts} say.
     */
    public static List<Violation> closedBy(Project resulting, List<AbstractOperation> operations,
                                           ContainmentFacts facts) {
        List<ReparentOperation> moves = new ArrayList<>();
        collect(operations, moves);
        if (moves.isEmpty()) {
            return List.of();
        }
        Map<ModelElementId, ModelElementId> container = new HashMap<>();
        for (ModelElementId id : resulting.elementIds()) {
            ModelElement element = resulting.elementForReading(id);
            if (element == null) {
                continue;
            }
            for (Map.Entry<String, List<ModelElementId>> refs : element.allReferences().entrySet()) {
                if (facts.containsThrough(element.type(), refs.getKey())) {
                    for (ModelElementId child : refs.getValue()) {
                        container.put(child, id);
                    }
                }
            }
        }
        List<Violation> out = new ArrayList<>();
        Set<ModelElementId> reported = new HashSet<>();
        for (ReparentOperation move : moves) {
            ModelElementId child = move.child();
            Set<ModelElementId> seen = new HashSet<>();
            for (ModelElementId at = move.newParent(); at != null && seen.add(at); at = container.get(at)) {
                if (at.equals(child)) {
                    if (reported.add(child)) {
                        out.add(new Violation(CODE, child.value(), move.newFeature(),
                                "moving " + child.value() + " into " + move.newParent().value() + "."
                                        + move.newFeature() + " puts it inside itself: a containment loop, which no "
                                        + "root reaches"));
                    }
                    break;
                }
            }
        }
        return out;
    }

    private static void collect(List<AbstractOperation> operations, List<ReparentOperation> into) {
        for (AbstractOperation op : operations) {
            if (op instanceof ReparentOperation move) {
                into.add(move);
            } else if (op instanceof CompositeOperation composite) {
                collect(composite.subOperations(), into);
            }
        }
    }
}
