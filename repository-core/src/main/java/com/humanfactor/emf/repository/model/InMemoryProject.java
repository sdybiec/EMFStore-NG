package com.humanfactor.emf.repository.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reference in-memory {@link Project}. Provides value equality and {@link #copy()}
 * so tests can assert algebra axioms such as cancellation
 * {@code (m + o) + o⁻¹ = m} by comparing whole-project states.
 */
public final class InMemoryProject implements Project, Serializable {

    private static final long serialVersionUID = 1L;

    private final Map<ModelElementId, ModelElement> elements = new LinkedHashMap<>();

    // Bumped only when the key set actually changes (add of a new id, remove of a present id). transient: a
    // deserialized project starts a fresh counter, which is correct — any index built over it starts fresh too.
    private transient long structuralVersion;

    @Override
    public boolean contains(ModelElementId id) {
        return elements.containsKey(id);
    }

    @Override
    public ModelElement element(ModelElementId id) {
        return elements.get(id);
    }

    @Override
    public void addElement(ModelElement element) {
        if (elements.put(element.id(), element) == null) {
            structuralVersion++; // a new id (replacing an existing element leaves the id set unchanged)
        }
    }

    @Override
    public void removeElement(ModelElementId id) {
        if (elements.remove(id) != null) {
            structuralVersion++;
        }
    }

    @Override
    public Iterable<ModelElementId> elementIds() {
        return new ArrayList<>(elements.keySet());
    }

    @Override
    public long structuralVersion() {
        return structuralVersion;
    }

    /** A deep, independent copy of the whole project state. */
    public InMemoryProject copy() {
        InMemoryProject c = new InMemoryProject();
        for (ModelElement e : elements.values()) {
            c.elements.put(e.id(), e.deepCopy());
        }
        return c;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof InMemoryProject p && p.elements.equals(elements);
    }

    @Override
    public int hashCode() {
        return elements.hashCode();
    }

    @Override
    public String toString() {
        return "InMemoryProject" + elements.values();
    }
}
