package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.Map;
import java.util.Objects;

/**
 * Puts, updates, or removes one entry of a map-valued feature — an EMF {@code EMap}
 * (spec §4.2, §4.1). The entry is addressed by its {@code key} (a datatype value);
 * {@code oldValue} and {@code newValue} are the {@link MapValue} cells before and after,
 * where a {@code null} cell means the key is absent:
 *
 * <ul>
 *   <li><b>put / update</b> — {@code newValue} non-null (was {@code oldValue}, which is
 *       {@code null} for a fresh key);</li>
 *   <li><b>remove</b> — {@code newValue} {@code null} (was {@code oldValue}).</li>
 * </ul>
 *
 * <p>Mirrors {@link AttributeOperation}'s old/new shape, keyed by the entry key, so
 * {@link #reverse()} simply swaps old and new and {@link #apply(Project)} is a robust no-op
 * when the target element does not exist.
 */
public final class MapOperation extends FeatureOperation {

    private static final long serialVersionUID = 1L;

    private final Object key;
    private final MapValue oldValue; // null ⇒ key absent before
    private final MapValue newValue; // null ⇒ key absent after (a removal)

    public MapOperation(ModelElementId elementId, String featureName, Object key,
                        MapValue oldValue, MapValue newValue) {
        super(elementId, featureName);
        this.key = Objects.requireNonNull(key, "key");
        this.oldValue = oldValue;
        this.newValue = newValue;
    }

    public Object key() {
        return key;
    }

    public MapValue oldValue() {
        return oldValue;
    }

    public MapValue newValue() {
        return newValue;
    }

    /**
     * The map feature, precisely — plus a wildcard for any element a cell on either side references.
     *
     * <p>A map over a containment value creates the incoming element and deletes the outgoing one as part of the
     * same put, so both are written by this operation even though neither is named by a feature of it. A key can
     * reference an element too, and that key element is created with the entry.
     */
    @Override
    public java.util.Set<FeatureTouch> involvedFeatures() {
        java.util.Set<FeatureTouch> touches = super.involvedFeatures();
        addReferenced(touches, oldValue);
        addReferenced(touches, newValue);
        if (key instanceof ModelElementId keyElement) {
            touches.add(FeatureTouch.wholeElement(keyElement));
        }
        return touches;
    }

    private static void addReferenced(java.util.Set<FeatureTouch> touches, MapValue cell) {
        if (cell != null && cell.isReference()) {
            touches.add(FeatureTouch.wholeElement(cell.reference()));
        }
    }

    @Override
    public void apply(Project project) {
        ModelElement element = project.element(elementId);
        if (element == null) {
            return;
        }
        Map<Object, MapValue> map = element.mapValues(featureName);
        if (newValue == null) {
            map.remove(key);
        } else {
            map.put(key, newValue);
        }
    }

    @Override
    public MapOperation reverse() {
        return new MapOperation(elementId, featureName, key, newValue, oldValue);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof MapOperation m
                && m.elementId.equals(elementId)
                && m.featureName.equals(featureName)
                && Objects.equals(m.key, key)
                && Objects.equals(m.oldValue, oldValue)
                && Objects.equals(m.newValue, newValue);
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementId, featureName, key, oldValue, newValue);
    }

    @Override
    public String toString() {
        return "Map(" + elementId + ", " + featureName + "[" + key + "]: " + oldValue + "→" + newValue + ")";
    }
}
