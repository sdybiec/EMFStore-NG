package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Sets a single-valued reference from {@code oldValue} to {@code newValue}
 * (spec §4.2). A {@code null} value means the reference is unset.
 */
public final class SingleReferenceOperation extends ReferenceOperation {

    // Pinned to the original auto-computed value so the persisted binary format survives method additions.
    private static final long serialVersionUID = 2323399325018417557L;

    private final ModelElementId oldValue;
    private final ModelElementId newValue;

    public SingleReferenceOperation(ModelElementId elementId, String featureName,
                                    ModelElementId oldValue, ModelElementId newValue) {
        this(elementId, featureName, false, null, oldValue, newValue);
    }

    public SingleReferenceOperation(ModelElementId elementId, String featureName,
                                    boolean bidirectional, String oppositeFeature,
                                    ModelElementId oldValue, ModelElementId newValue) {
        super(elementId, featureName, bidirectional, oppositeFeature);
        this.oldValue = oldValue;
        this.newValue = newValue;
    }

    public ModelElementId oldValue() {
        return oldValue;
    }

    public ModelElementId newValue() {
        return newValue;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<ModelElementId> ref = element.references(featureName);
        if (newValue != null && ref.size() == 1 && newValue.equals(ref.get(0))) {
            // Already so. Not "clear, then add the same value": on a live bidirectional reference the clear takes this
            // element out of the opposite list and the add appends it back at the end, reordering a list this
            // operation does not name (design ledger, 2026-12-09). On the neutral model the two are the same.
            return;
        }
        ref.clear();
        if (newValue != null) {
            ref.add(newValue);
        }
    }

    @Override
    public Set<ModelElementId> involvedModelElements() {
        Set<ModelElementId> ids = super.involvedModelElements();
        if (oldValue != null) {
            ids.add(oldValue);
        }
        if (newValue != null) {
            ids.add(newValue);
        }
        return ids;
    }

    /**
     * The owner's own feature, precisely — plus what this link writes at its far end.
     *
     * <p>Setting a reference writes one side or two. When it is bidirectional, the far element's <em>opposite</em>
     * feature is written as well, and this operation knows that feature's name, so it says it. Naming it matters
     * rather than merely being tidy: one bidirectional edit is recorded as two operations, this one and its mirror
     * on the far element, and a consumer reconciling observed writes against expected ones sees each of them claim
     * to write the other's owner. If that claim were a wildcard, the mirror's write to <em>this</em> owner would be
     * an unattributable "somewhere in that element" that a precise expectation cannot account for, and the two
     * halves of one edit would accuse each other.
     *
     * <p>When the reference is <em>not</em> bidirectional the far end is written through no feature of its own — a
     * containment link re-parents it, a plain cross-reference only points at it — so the wildcard is the honest
     * answer there. The containment case loses nothing by it: the same edit records a
     * {@link CreateDeleteOperation} for the element, which carries the wildcard anyway.
     */
    @Override
    public Set<FeatureTouch> involvedFeatures() {
        Set<FeatureTouch> touches = super.involvedFeatures();
        addFarEnd(touches, oldValue);
        addFarEnd(touches, newValue);
        return touches;
    }

    private void addFarEnd(Set<FeatureTouch> touches, ModelElementId far) {
        if (far == null) {
            return;
        }
        touches.add(bidirectional && oppositeFeature != null
                ? FeatureTouch.of(far, oppositeFeature)
                : FeatureTouch.wholeElement(far));
    }

    @Override
    public SingleReferenceOperation reverse() {
        return new SingleReferenceOperation(
                elementId, featureName, bidirectional, oppositeFeature, newValue, oldValue);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SingleReferenceOperation s
                && s.elementId.equals(elementId)
                && s.featureName.equals(featureName)
                && Objects.equals(s.oldValue, oldValue)
                && Objects.equals(s.newValue, newValue);
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementId, featureName, oldValue, newValue);
    }

    @Override
    public String toString() {
        return "SingleRef(" + elementId + ", " + featureName + ": " + oldValue + "→" + newValue + ")";
    }
}
