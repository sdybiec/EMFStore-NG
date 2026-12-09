package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Objects;

/**
 * Adds ({@code isAdd == true}) or removes ({@code isAdd == false}) one {@link FeatureMapEntry} at
 * {@code index} of a feature-map-valued feature — an EMF {@code FeatureMap} (spec §4.2, §4.1). A feature map
 * is an ordered list of {@code (member feature, value)} entries; this is the fine-grained list edit for it,
 * mirroring {@link MultiReferenceOperation}'s index-addressed add/remove but carrying a compound entry
 * (feature + value cell) rather than a bare id.
 *
 * <p>The reverse of an add at {@code index} is a remove of the same entry at {@code index}, and vice versa,
 * so cancellation restores the original ordered list. {@link #apply(Project)} is a robust no-op when the
 * element does not exist or the index is out of range.
 *
 * <p>A reorder within the group (e.g. dragging a member in the editor) is the {@link FeatureMapMoveOperation}
 * subclass rather than a remove/add pair, so the moved entry — and any element it contains — is preserved.
 */
public class FeatureMapOperation extends FeatureOperation {

    private static final long serialVersionUID = 1L;

    protected final boolean isAdd;
    protected final int index;
    protected final FeatureMapEntry entry;
    /**
     * Whether the entry's <b>member</b> feature is unique — holds a given value at most once — as the recording client's
     * metamodel declares it. Merge metadata, like {@link MultiAttributeOperation#unique()}: the neutral model holds a
     * feature map as a bag and cannot know, so the recorder says. A merge re-applying a unique add whose entry the
     * group already holds drops it (set-union), which is how two users adding the same citation, or the same note,
     * converge on one entry instead of a duplicate a live EMF model refuses. Excluded from identity, as for the other
     * two flags. {@code false} — a bag, today's behaviour — when not said, including for every record written before it
     * existed.
     */
    private final boolean unique;

    public FeatureMapOperation(ModelElementId elementId, String featureName,
                               boolean isAdd, int index, FeatureMapEntry entry) {
        this(elementId, featureName, isAdd, index, entry, false);
    }

    public FeatureMapOperation(ModelElementId elementId, String featureName,
                               boolean isAdd, int index, FeatureMapEntry entry, boolean unique) {
        super(elementId, featureName);
        this.isAdd = isAdd;
        this.index = index;
        this.entry = Objects.requireNonNull(entry, "entry");
        this.unique = unique;
    }

    /** See the field: whether the member feature holds a value at most once. */
    public boolean unique() {
        return unique;
    }

    public boolean isAdd() {
        return isAdd;
    }

    public int index() {
        return index;
    }

    public FeatureMapEntry entry() {
        return entry;
    }

    /**
     * The group feature, precisely — plus a wildcard for the element the entry references, when it references one.
     *
     * <p>A feature-map entry over a containment member carries an element, and adding or removing the entry creates
     * or deletes it: a write to that element that this operation causes and does not otherwise name. The member's
     * own feature is deliberately not named, because a recorder observing this edit is told to treat the group's
     * notification as authoritative and discard the derived member view — so the member feature never appears in
     * anything there is to reconcile against.
     */
    @Override
    public java.util.Set<FeatureTouch> involvedFeatures() {
        java.util.Set<FeatureTouch> touches = super.involvedFeatures();
        if (entry.isReference()) {
            touches.add(FeatureTouch.wholeElement(entry.value().reference()));
        }
        return touches;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<FeatureMapEntry> list = element.featureMap(featureName);
        if (isAdd) {
            if (index >= 0 && index <= list.size()) {
                list.add(index, entry);
            }
        } else if (index >= 0 && index < list.size() && list.get(index).equals(entry)) {
            list.remove(index);
        }
    }

    @Override
    public FeatureMapOperation reverse() {
        return new FeatureMapOperation(elementId, featureName, !isAdd, index, entry, unique);
    }

    @Override
    public boolean equals(Object o) {
        // Exact-class: a FeatureMapMoveOperation (a subtype carrying isAdd == false) must never equal a plain remove.
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        FeatureMapOperation f = (FeatureMapOperation) o;
        return f.isAdd == isAdd
                && f.index == index
                && f.elementId.equals(elementId)
                && f.featureName.equals(featureName)
                && f.entry.equals(entry);
    }

    @Override
    public int hashCode() {
        return Objects.hash(getClass(), elementId, featureName, isAdd, index, entry);
    }

    @Override
    public String toString() {
        return "FeatureMap(" + elementId + ", " + featureName + ", "
                + (isAdd ? "add" : "remove") + " " + entry + " @" + index + ")";
    }
}
