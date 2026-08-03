package com.humanfactor.emf.repository.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Default in-memory {@link ModelElement}. Serializable so operations can embed created/
 * deleted elements and persist them (spec §4.2, §14.2). Value-equal to any
 * {@link ModelElement} with the same id, type, attributes, and non-empty references.
 */
public final class InMemoryModelElement implements ModelElement, Serializable {

    private static final long serialVersionUID = 1L;

    private final ModelElementId id;
    private final String type;
    private final Map<String, Object> attributes = new LinkedHashMap<>();
    private final Map<String, List<ModelElementId>> references = new LinkedHashMap<>();

    public InMemoryModelElement(ModelElementId id, String type) {
        this.id = Objects.requireNonNull(id, "id");
        this.type = type;
    }

    @Override
    public ModelElementId id() {
        return id;
    }

    @Override
    public String type() {
        return type;
    }

    @Override
    public Object getAttribute(String feature) {
        return attributes.get(feature);
    }

    @Override
    public void setAttribute(String feature, Object value) {
        if (value == null) {
            attributes.remove(feature);
        } else {
            attributes.put(feature, value);
        }
    }

    @Override
    public List<ModelElementId> references(String feature) {
        return references.computeIfAbsent(feature, k -> new ArrayList<>());
    }

    @Override
    public Map<String, Object> attributes() {
        return attributes;
    }

    @Override
    public Map<String, List<ModelElementId>> allReferences() {
        return references;
    }

    @Override
    public InMemoryModelElement deepCopy() {
        InMemoryModelElement copy = new InMemoryModelElement(id, type);
        copy.attributes.putAll(attributes);
        for (Map.Entry<String, List<ModelElementId>> e : references.entrySet()) {
            copy.references.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        return copy;
    }

    /** Empty reference lists are equivalent to absent references (for equality). */
    static Map<String, List<ModelElementId>> nonEmptyReferences(ModelElement element) {
        Map<String, List<ModelElementId>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<ModelElementId>> e : element.allReferences().entrySet()) {
            if (!e.getValue().isEmpty()) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ModelElement m
                && id.equals(m.id())
                && Objects.equals(type, m.type())
                && attributes.equals(m.attributes())
                && nonEmptyReferences(this).equals(nonEmptyReferences(m));
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, type, attributes, nonEmptyReferences(this));
    }

    @Override
    public String toString() {
        return "ModelElement(" + id + ", type=" + type + ", attrs=" + attributes
                + ", refs=" + references + ")";
    }
}
