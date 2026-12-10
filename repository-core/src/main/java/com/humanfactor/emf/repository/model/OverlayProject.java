package com.humanfactor.emf.repository.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A copy-on-write neutral {@link Project} over another project, which it never writes.
 *
 * <p>An element is copied into the overlay, as a neutral {@link ModelElement#deepCopy() deep copy}, the first time it
 * is asked for {@link #element(ModelElementId) for writing}; everything else is read through to the base. So what an
 * overlay costs follows the elements written to it, not the size of the base, and every operation applied to it has
 * neutral semantics whatever the base is — a live EMF model included. This is what the merge runs on when it must not
 * touch the user's model until it knows its result (design note {@code metamodel-aware-merging.md}, §4.2):
 * {@link OverlayDiff#apply} then writes that result into the base.
 *
 * <p>Two questions a live base answers differently from a neutral one are carried across rather than dropped. Which
 * elements reference a set of targets is the base's answer corrected for what the overlay changed. Whether a move
 * closes a containment cycle is answered on the overlay's own state, using the base's knowledge of which features
 * are containment ({@link Project#containsThrough}); a neutral base knows none and so answers no, as it does today.
 */
public final class OverlayProject implements Project {

    private final Project base;
    /** Elements written or created here, in first-touch order: the diff's subjects. */
    private final Map<ModelElementId, ModelElement> written = new LinkedHashMap<>();
    /** Base elements removed here. */
    private final Set<ModelElementId> removed = new LinkedHashSet<>();
    private long structuralVersion;

    public OverlayProject(Project base) {
        this.base = base;
    }

    /** The project this overlays, which it has not written. */
    public Project base() {
        return base;
    }

    /** Ids written or created in the overlay, in first-touch order (not including removals). */
    public Set<ModelElementId> writtenIds() {
        return new LinkedHashSet<>(written.keySet());
    }

    /** Base ids the overlay removed. */
    public Set<ModelElementId> removedIds() {
        return new LinkedHashSet<>(removed);
    }

    /** Whether the overlay changed nothing, so applying it would write nothing. */
    public boolean isUntouched() {
        return written.isEmpty() && removed.isEmpty();
    }

    @Override
    public boolean contains(ModelElementId id) {
        if (removed.contains(id)) {
            return false;
        }
        return written.containsKey(id) || base.contains(id);
    }

    @Override
    public ModelElement element(ModelElementId id) {
        if (removed.contains(id)) {
            return null;
        }
        ModelElement own = written.get(id);
        if (own != null) {
            return own;
        }
        ModelElement read = base.elementForReading(id);
        if (read == null) {
            return null;
        }
        ModelElement copy = read.deepCopy();
        written.put(id, copy);
        return copy;
    }

    @Override
    public ModelElement elementForReading(ModelElementId id) {
        if (removed.contains(id)) {
            return null;
        }
        ModelElement own = written.get(id);
        return own != null ? own : base.elementForReading(id);
    }

    @Override
    public void addElement(ModelElement element) {
        ModelElementId id = element.id();
        if (!contains(id)) {
            structuralVersion++;
        }
        removed.remove(id);
        written.put(id, element);
    }

    @Override
    public void removeElement(ModelElementId id) {
        if (contains(id)) {
            structuralVersion++;
        }
        written.remove(id);
        if (base.contains(id)) {
            removed.add(id);
        }
    }

    @Override
    public Iterable<ModelElementId> elementIds() {
        List<ModelElementId> ids = new ArrayList<>();
        for (ModelElementId id : base.elementIds()) {
            if (!removed.contains(id)) {
                ids.add(id);
            }
        }
        for (ModelElementId id : written.keySet()) {
            if (!base.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    /** The base does not change while it is overlaid, so its counter plus the overlay's own is monotonic. */
    @Override
    public long structuralVersion() {
        return base.structuralVersion() + structuralVersion;
    }

    @Override
    public Project copy() {
        InMemoryProject snapshot = new InMemoryProject();
        for (ModelElementId id : elementIds()) {
            snapshot.addElement(elementForReading(id).deepCopy());
        }
        return snapshot;
    }

    /** The base's referrers, less those the overlay rewrote or removed, plus the overlay's own that name a target. */
    @Override
    public Set<ModelElementId> referrersOf(Set<ModelElementId> targets) {
        Set<ModelElementId> referrers = new LinkedHashSet<>();
        for (ModelElementId id : base.referrersOf(targets)) {
            if (!written.containsKey(id) && !removed.contains(id)) {
                referrers.add(id);
            }
        }
        for (ModelElement element : written.values()) {
            if (Referrers.names(element, targets)) {
                referrers.add(element.id());
            }
        }
        return referrers;
    }

    @Override
    public boolean containsThrough(String type, String feature) {
        return base.containsThrough(type, feature);
    }

    /**
     * Whether making {@code child} a content of {@code newParent} would put it inside itself, on the overlay's state:
     * walks up from the new parent through the elements that hold each one through a containment feature.
     */
    @Override
    public boolean closesContainmentCycle(ModelElementId child, ModelElementId newParent) {
        Set<ModelElementId> seen = new HashSet<>();
        ModelElementId at = newParent;
        while (at != null && seen.add(at)) {
            if (at.equals(child)) {
                return true;
            }
            at = containerOf(at);
        }
        return false;
    }

    private ModelElementId containerOf(ModelElementId id) {
        Set<ModelElementId> target = Set.of(id);
        for (ModelElementId candidate : referrersOf(target)) {
            ModelElement holder = elementForReading(candidate);
            if (holder == null) {
                continue;
            }
            for (Map.Entry<String, List<ModelElementId>> refs : holder.allReferences().entrySet()) {
                if (refs.getValue().contains(id) && containsThrough(holder.type(), refs.getKey())) {
                    return candidate;
                }
            }
        }
        return null;
    }
}
