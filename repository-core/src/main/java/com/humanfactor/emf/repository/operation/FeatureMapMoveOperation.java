package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Objects;

/**
 * Moves one {@link FeatureMapEntry} from {@code oldIndex} to {@code newIndex} within a feature-map group
 * (spec §4.2). This is the reorder analogue of {@link MReferenceMoveOperation} for a {@code FeatureMap} — a
 * drag-and-drop reorder of a group member (e.g. EXTLibrary's {@code writers}, a derived view over the
 * {@code people} group) moves an entry within the persistent group rather than adding/removing it, so the
 * entry and any element it contains are preserved. The reverse moves it back.
 */
public final class FeatureMapMoveOperation extends FeatureMapOperation {

    private static final long serialVersionUID = 1L;

    private final int oldIndex;
    private final int newIndex;

    public FeatureMapMoveOperation(ModelElementId elementId, String featureName,
                                   FeatureMapEntry entry, int oldIndex, int newIndex) {
        super(elementId, featureName, false, oldIndex, entry);
        this.oldIndex = oldIndex;
        this.newIndex = newIndex;
    }

    public int oldIndex() {
        return oldIndex;
    }

    public int newIndex() {
        return newIndex;
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        List<FeatureMapEntry> list = element.featureMap(featureName);
        if (!MultiReferenceOperation.removeAtIndexOrValue(list, oldIndex, entry)) {
            return; // zero effect if the entry is not present
        }
        int i = Math.min(Math.max(newIndex, 0), list.size());
        list.add(i, entry);
    }

    @Override
    public FeatureMapMoveOperation reverse() {
        return new FeatureMapMoveOperation(elementId, featureName, entry, newIndex, oldIndex);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof FeatureMapMoveOperation m
                && m.elementId.equals(elementId)
                && m.featureName.equals(featureName)
                && m.entry.equals(entry)
                && m.oldIndex == oldIndex
                && m.newIndex == newIndex;
    }

    @Override
    public int hashCode() {
        return Objects.hash(FeatureMapMoveOperation.class, elementId, featureName, entry, oldIndex, newIndex);
    }

    @Override
    public String toString() {
        return "FeatureMapMove(" + elementId + ", " + featureName + ", " + entry
                + ": " + oldIndex + "→" + newIndex + ")";
    }
}
