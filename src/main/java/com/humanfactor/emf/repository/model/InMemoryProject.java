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
        elements.put(element.id(), element);
    }

    @Override
    public void removeElement(ModelElementId id) {
        elements.remove(id);
    }

    @Override
    public Iterable<ModelElementId> elementIds() {
        return new ArrayList<>(elements.keySet());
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
