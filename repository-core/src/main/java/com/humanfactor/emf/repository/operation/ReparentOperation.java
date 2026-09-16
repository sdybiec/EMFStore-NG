package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Moves one element from the containment feature that holds it into another — a <b>reparent</b>, as one operation
 * (spec §4.2, the move-vs-move class).
 *
 * <h2>Why this exists, when two operations already said it</h2>
 * A reparent used to be recorded as a remove from the old parent's list and an add to the new parent's: two
 * {@link MultiReferenceOperation}s on <b>two different owner elements</b>. Each is well formed, and
 * {@code FineGrainedConflictStrategy} grades a feature-operation pair only when the two share an owner and a
 * feature — so two actors moving one child to two different parents produced operations the detector could not
 * pair. The merge graded <b>zero</b> decisions, set-union applied each add to its own owner, and the child ended
 * up in both parents. {@code SingleContainerConstraint} could see the resulting state; nothing could see the
 * conflict.
 *
 * <p>The defect was not in the detector's rule. It was that the two-operation form <em>has no shared key</em>:
 * there is no element both sides edit. Naming the move as one operation gives it one.
 *
 * <h2>The key is the CHILD, and that is the whole point</h2>
 * {@link #modelElementId()} answers with the element being moved, not with either parent — so two reparents of one
 * child pair on the existing (element, feature) rule with no new pairing axis in the detector. Every other
 * {@link FeatureOperation} answers with the element whose feature it writes; this one deliberately does not,
 * because the elements it writes are exactly the two the two sides disagree about.
 *
 * <p>Readers of {@code modelElementId()} should know that. {@code involvedModelElements()} and
 * {@code involvedFeatures()} are both overridden below to name all three elements and both written features, so a
 * consumer asking what this touches gets the truth; only the pairing key is narrowed.
 *
 * <h2>{@link #featureName()} is the OLD feature, and from a common base that is sound</h2>
 * A merge compares two sides that diverged from one base. In that base the child sits in exactly one container, so
 * <b>both sides see the same old parent and old feature</b> — the old side is what they agree on and the new side
 * is what they disagree about. Keying on the old feature therefore pairs the two reparents that matter, and a pair
 * that genuinely disagrees about where the child came from is not reachable from one base.
 *
 * <h2>What this does not do</h2>
 * It does not rewrite history. An operation stream already recorded as remove-plus-add stays that shape and keeps
 * the old behaviour; only a recorder that emits this class gets the conflict graded. Nor does it move anything the
 * child owns — a subtree follows its root because containment is a property of the edge, and the edge is what
 * moves.
 */
public final class ReparentOperation extends FeatureOperation {

    private static final long serialVersionUID = 1L;

    private final ModelElementId oldParent;
    private final int oldIndex;
    private final ModelElementId newParent;
    private final String newFeature;
    private final int newIndex;

    /**
     * @param child      the element being moved — also this operation's {@link #modelElementId() pairing key}
     * @param oldParent  the container it is leaving
     * @param oldFeature the containment feature on {@code oldParent} that holds it — this operation's
     *                   {@link #featureName()}
     * @param oldIndex   its index in that feature, so the reverse puts it back where it was
     * @param newParent  the container it is joining
     * @param newFeature the containment feature on {@code newParent} to put it in
     * @param newIndex   the index to insert at, clamped to the list on apply
     */
    public ReparentOperation(ModelElementId child, ModelElementId oldParent, String oldFeature, int oldIndex,
                             ModelElementId newParent, String newFeature, int newIndex) {
        super(child, oldFeature);
        this.oldParent = Objects.requireNonNull(oldParent, "oldParent");
        this.oldIndex = oldIndex;
        this.newParent = Objects.requireNonNull(newParent, "newParent");
        this.newFeature = Objects.requireNonNull(newFeature, "newFeature");
        this.newIndex = newIndex;
    }

    /** The element being moved. */
    public ModelElementId child() {
        return elementId;
    }

    public ModelElementId oldParent() {
        return oldParent;
    }

    /** The containment feature on {@link #oldParent()} — the same value as {@link #featureName()}. */
    public String oldFeature() {
        return featureName;
    }

    public int oldIndex() {
        return oldIndex;
    }

    public ModelElementId newParent() {
        return newParent;
    }

    public String newFeature() {
        return newFeature;
    }

    public int newIndex() {
        return newIndex;
    }

    /** Whether {@code other} puts the child in the same place this does — the two sides agreeing rather than racing. */
    public boolean agreesWith(ReparentOperation other) {
        return newParent.equals(other.newParent) && newFeature.equals(other.newFeature);
    }

    /**
     * Detaches the child from its old container and inserts it into the new one.
     *
     * <p>Zero effect when either end is missing, and when the child is not where this operation says it was —
     * the same tolerance every other operation here has for being replayed against a state that moved on. A
     * partial apply would be worse than none: removing the child without re-attaching it is the orphan case no
     * invariant can report.
     *
     * <h2>The add is conditional, because references are unique</h2>
     * Every EMF {@code EReference} is {@code isUnique()}, and the rest of this package already honours that: the
     * recorder skips a duplicate add, and the merge trims a synthesized redundant one. This operation did not, and
     * inserted unconditionally — so a replay that found the child <b>already in the destination</b> produced the
     * one thing a containment feature must never hold, the same element twice, in the feature whose entire meaning
     * is single ownership.
     *
     * <p>Reachable without any concurrency. The power-cut soak committed one batch twice (seed 23): the re-run
     * {@code MultiRef(P, parts, add [child])} succeeded, because the first reparent had already moved the child to
     * {@code Q}, and the re-run reparent then removed it from {@code P} and added it to {@code Q} beside itself.
     * Two operations that are each individually tolerant of a state that moved on, composing into a state neither
     * would produce alone.
     *
     * <p>The detach still happens in that case. That is the point rather than an edge: reaching here means the
     * child was in <em>both</em> containers, and removing the source edge is exactly the repair — it converges on
     * the state the operation describes instead of preserving a violation it did not create.
     */
    @Override
    public void apply(Project project) {
        ModelElement from = project.element(oldParent);
        ModelElement to = project.element(newParent);
        if (from == null || to == null) {
            return;
        }
        List<ModelElementId> source = from.references(featureName);
        if (!source.remove(elementId)) {
            return; // not where we were told it was — leave both ends alone
        }
        List<ModelElementId> target = to.references(newFeature);
        if (target.contains(elementId)) {
            return; // already there — the detach above is the whole effect, and a second copy is unrepresentable
        }
        target.add(Math.min(Math.max(newIndex, 0), target.size()), elementId);
    }

    /** The move back: the two ends swapped, so applying both in order restores the base exactly. */
    @Override
    public ReparentOperation reverse() {
        return new ReparentOperation(elementId, newParent, newFeature, newIndex, oldParent, featureName, oldIndex);
    }

    /**
     * All three elements this touches — the child and both containers.
     *
     * <p>Wider than {@link #modelElementId()} on purpose. The pairing key is narrowed to the child so the detector
     * can pair two reparents; everything that asks what an operation <em>reaches</em> — the commit validator, a
     * blast radius, a rejection closure — has to see the parents too, or it reasons about a move as though only
     * one element were involved.
     */
    @Override
    public Set<ModelElementId> involvedModelElements() {
        Set<ModelElementId> involved = new LinkedHashSet<>();
        involved.add(elementId);
        involved.add(oldParent);
        involved.add(newParent);
        return involved;
    }

    /**
     * The two features actually written: the old parent's and the new parent's.
     *
     * <p>The inherited implementation would answer {@code (child, oldFeature)}, which is the pairing key rather
     * than a write — this operation does not touch any feature of the child at all.
     */
    @Override
    public Set<FeatureTouch> involvedFeatures() {
        Set<FeatureTouch> touches = new LinkedHashSet<>();
        touches.add(FeatureTouch.of(oldParent, featureName));
        touches.add(FeatureTouch.of(newParent, newFeature));
        return touches;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ReparentOperation r
                && r.elementId.equals(elementId)
                && r.featureName.equals(featureName)
                && r.oldParent.equals(oldParent)
                && r.oldIndex == oldIndex
                && r.newParent.equals(newParent)
                && r.newFeature.equals(newFeature)
                && r.newIndex == newIndex;
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementId, featureName, oldParent, oldIndex, newParent, newFeature, newIndex);
    }

    @Override
    public String toString() {
        return "Reparent(" + elementId + ": " + oldParent + "." + featureName
                + " -> " + newParent + "." + newFeature + ")";
    }
}
