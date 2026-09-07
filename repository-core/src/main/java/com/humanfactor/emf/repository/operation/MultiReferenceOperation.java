package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Adds ({@code isAdd == true}) or removes ({@code isAdd == false}) one or more
 * referenced elements at {@code index} in a multi-valued reference (spec §4.2).
 *
 * <p>The reverse of an add is a remove of the same values at the same index, and
 * vice versa — so cancellation restores the original ordered list.
 *
 * <p>{@link #unique() Uniqueness} is a per-feature property that mirrors EMF's {@code EReference.isUnique()}: a unique
 * reference cannot hold the same target twice (the default, and always the case for an EMF {@code EReference}), while a
 * <b>non</b>-unique reference (e.g. the interleaved reference values of a mixed/ordered predicate) may repeat a target.
 * The flag is metadata read by the merge's re-record ({@code MergeRerecord}): for a unique reference a synthesized add
 * of an already-present target is trimmed away, so concurrent identical adds converge to one occurrence (set-union)
 * rather than a duplicate. {@link #apply} itself is literal and index-faithful regardless — the flag never changes the
 * forward/reverse effect of a well-formed operation, so the operation stays a clean invertible primitive shared with
 * the non-unique multi-attribute path.
 */
public class MultiReferenceOperation extends ReferenceOperation {

    // Pinned to the original auto-computed value so the persisted binary format survives method additions.
    private static final long serialVersionUID = 3584582241061204727L;

    protected final boolean isAdd;
    protected final int index;
    protected final List<ModelElementId> values;
    /** Whether the target reference is unique (no duplicate targets); true for every EMF {@code EReference}. */
    protected final boolean unique;

    public MultiReferenceOperation(ModelElementId elementId, String featureName,
                                   boolean isAdd, int index, List<ModelElementId> values) {
        this(elementId, featureName, false, null, isAdd, index, values, true);
    }

    public MultiReferenceOperation(ModelElementId elementId, String featureName,
                                   boolean bidirectional, String oppositeFeature,
                                   boolean isAdd, int index, List<ModelElementId> values) {
        this(elementId, featureName, bidirectional, oppositeFeature, isAdd, index, values, true);
    }

    public MultiReferenceOperation(ModelElementId elementId, String featureName,
                                   boolean bidirectional, String oppositeFeature,
                                   boolean isAdd, int index, List<ModelElementId> values, boolean unique) {
        super(elementId, featureName, bidirectional, oppositeFeature);
        this.isAdd = isAdd;
        this.index = index;
        this.values = List.copyOf(values);
        this.unique = unique;
    }

    public boolean isAdd() {
        return isAdd;
    }

    public int index() {
        return index;
    }

    public List<ModelElementId> values() {
        return values;
    }

    /** Whether the reference is unique (no duplicate targets); true for every EMF {@code EReference}. */
    public boolean unique() {
        return unique;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<ModelElementId> ref = element.references(featureName);
        int i = Math.min(Math.max(index, 0), ref.size());
        if (isAdd) {
            ref.addAll(i, values);
        } else {
            removeBlockOrValues(ref, i, values);
        }
    }

    /**
     * Removes {@code values} from {@code ref}. When the contiguous block at {@code index} equals {@code values} — the
     * shape a {@link #reverse() reverse}-of-add and an index-recorded single/range remove take — it is cleared
     * <b>positionally</b>, so the remove is the exact inverse of the index-based add even when a value repeats in the
     * list (the property operation-based merge convergence needs). Otherwise (a non-contiguous multi-remove, or an
     * index that no longer lines up) it falls back to removing one occurrence of each value.
     */
    static <E> void removeBlockOrValues(List<E> list, int index, List<E> values) {
        int end = Math.min(index + values.size(), list.size());
        if (list.subList(index, end).equals(values)) {
            list.subList(index, end).clear();
        } else {
            for (E value : values) {
                list.remove(value);
            }
        }
    }

    /**
     * Removes the single occurrence of {@code value} a move recorded at {@code index}. When {@code index} still holds
     * {@code value} it is removed <b>positionally</b>, so a move of a value that repeats in the list picks the
     * recorded occurrence rather than the first one — making the move's {@link #reverse() reverse} its exact inverse
     * (the property operation-based merge convergence needs; see {@code MReferenceMoveOperation}). Otherwise (the
     * index no longer lines up, e.g. after a concurrent reshape) it falls back to removing the first occurrence by
     * value. Returns {@code false} without mutating when the value is absent, so an apply on a stale list is a no-op.
     */
    static <E> boolean removeAtIndexOrValue(List<E> list, int index, E value) {
        if (index >= 0 && index < list.size() && Objects.equals(list.get(index), value)) {
            list.remove(index);
            return true;
        }
        return list.remove(value);
    }

    @Override
    public MultiReferenceOperation reverse() {
        return new MultiReferenceOperation(
                elementId, featureName, bidirectional, oppositeFeature, !isAdd, index, values, unique);
    }

    @Override
    public Set<ModelElementId> involvedModelElements() {
        Set<ModelElementId> ids = super.involvedModelElements();
        ids.addAll(values); // the referenced elements added/removed/moved (the move subclass reuses values)
        return ids;
    }

    /**
     * The owner's own feature, precisely — plus what this link writes at each referenced element.
     *
     * <p>Exactly {@link SingleReferenceOperation#involvedFeatures()}'s rule, for the many-valued case: the
     * <em>opposite</em> feature by name when the reference is bidirectional, because one such edit is recorded as
     * two operations that would otherwise each hold the other's owner as an unattributable wildcard; the
     * whole-element wildcard otherwise, because a far end that is re-parented or merely pointed at is written
     * through no feature of its own.
     */
    @Override
    public Set<FeatureTouch> involvedFeatures() {
        Set<FeatureTouch> touches = super.involvedFeatures();
        for (ModelElementId value : values) {
            touches.add(bidirectional && oppositeFeature != null
                    ? FeatureTouch.of(value, oppositeFeature)
                    : FeatureTouch.wholeElement(value));
        }
        return touches;
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        MultiReferenceOperation m = (MultiReferenceOperation) o;
        // {@code unique} is intentionally excluded from identity: it is per-feature metadata that always agrees
        // between two operations on the same feature, so it never distinguishes genuinely different operations, and
        // excluding it keeps equality stable across legacy-serialized operations that predate the field (they
        // deserialize with the default). Cancellation/canonization, which lean on equality, care only about
        // value/index, not uniqueness.
        return m.isAdd == isAdd
                && m.index == index
                && m.elementId.equals(elementId)
                && m.featureName.equals(featureName)
                && m.values.equals(values);
    }

    @Override
    public int hashCode() {
        return Objects.hash(getClass(), elementId, featureName, isAdd, index, values);
    }

    @Override
    public String toString() {
        return "MultiRef(" + elementId + ", " + featureName + ", "
                + (isAdd ? "add" : "remove") + " " + values + " @" + index + ")";
    }

    static List<ModelElementId> single(ModelElementId value) {
        List<ModelElementId> l = new ArrayList<>(1);
        l.add(value);
        return l;
    }
}
