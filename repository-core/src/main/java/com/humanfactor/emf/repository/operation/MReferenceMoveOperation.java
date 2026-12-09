package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Objects;

/**
 * Moves a referenced element from {@code oldIndex} to {@code newIndex} in an ordered
 * multi-valued reference (spec §4.2). The reverse moves it back.
 */
public final class MReferenceMoveOperation extends MultiReferenceOperation {

    /**
     * Pinned to the value the JVM had been computing for this class, so every operation already persisted keeps
     * decoding and the next method added here does not silently invalidate it.
     *
     * <p>Found by sweeping the durable taxonomy after {@code FeatureOperation}, {@code ReferenceOperation} and
     * {@code CreateDeleteOperation} broke the legacy golden blob for exactly this reason: with no declared
     * identity, a class's wire identity is a hash over its own member signatures, and adding a method changes it.
     * The value is the one that was already in force, recovered rather than chosen, so pinning it changes nothing
     * on the wire today and removes the trapdoor for good.
     */
    private static final long serialVersionUID = 8807323575944137332L;

    private final int oldIndex;
    private final int newIndex;
    private final ModelElementId value;

    public MReferenceMoveOperation(ModelElementId elementId, String featureName,
                                   ModelElementId value, int oldIndex, int newIndex) {
        super(elementId, featureName, false, oldIndex, single(value));
        this.value = value;
        this.oldIndex = oldIndex;
        this.newIndex = newIndex;
    }

    public int oldIndex() {
        return oldIndex;
    }

    public int newIndex() {
        return newIndex;
    }

    public ModelElementId value() {
        return value;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<ModelElementId> ref = element.references(featureName);
        if (ref instanceof com.humanfactor.emf.repository.model.ReorderableList reorderable) {
            // One change, not a remove and an add: on a live bidirectional reference those would rewrite the other
            // end's order too. Same final position as below: the removal shortens the list by one before the insert.
            int from = oldIndex >= 0 && oldIndex < ref.size() && value.equals(ref.get(oldIndex))
                    ? oldIndex : ref.indexOf(value);
            if (from < 0) {
                return; // zero effect if the value is not present
            }
            int to = Math.min(Math.max(newIndex, 0), ref.size() - 1);
            if (to != from) {
                reorderable.reorder(to, from);
            }
            return;
        }
        if (!removeAtIndexOrValue(ref, oldIndex, value)) {
            return; // zero effect if the value is not present
        }
        int i = Math.min(Math.max(newIndex, 0), ref.size());
        ref.add(i, value);
    }

    @Override
    public MReferenceMoveOperation reverse() {
        return new MReferenceMoveOperation(elementId, featureName, value, newIndex, oldIndex);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof MReferenceMoveOperation m
                && m.elementId.equals(elementId)
                && m.featureName.equals(featureName)
                && m.value.equals(value)
                && m.oldIndex == oldIndex
                && m.newIndex == newIndex;
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementId, featureName, value, oldIndex, newIndex);
    }

    @Override
    public String toString() {
        return "MoveRef(" + elementId + ", " + featureName + ", " + value
                + ": " + oldIndex + "→" + newIndex + ")";
    }
}
