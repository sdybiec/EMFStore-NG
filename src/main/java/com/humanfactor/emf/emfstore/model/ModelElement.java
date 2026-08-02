package com.humanfactor.emf.emfstore.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A node of the model graph (spec §4.1): a typed element identified by a
 * {@link ModelElementId}, holding attribute values and references to other nodes.
 *
 * <p>References are stored uniformly as ordered lists keyed by feature name; a
 * single-valued reference is a list of size 0 or 1. This keeps single- and
 * multi-valued reference operations symmetric.
 */
public final class ModelElement implements Serializable {

    private static final long serialVersionUID = 1L;

    private final ModelElementId id;
    private final String type;
    private final Map<String, Object> attributes = new LinkedHashMap<>();
    private final Map<String, List<ModelElementId>> references = new LinkedHashMap<>();

    public ModelElement(ModelElementId id, String type) {
        this.id = Objects.requireNonNull(id, "id");
        this.type = type;
    }

    public ModelElementId id() {
        return id;
    }

    /** Metamodel type (EClass name); may be null in metamodel-agnostic tests. */
    public String type() {
        return type;
    }

    public Object getAttribute(String feature) {
        return attributes.get(feature);
    }

    /** Sets (or, with {@code null}, clears) an attribute value. */
    public void setAttribute(String feature, Object value) {
        if (value == null) {
            attributes.remove(feature);
        } else {
            attributes.put(feature, value);
        }
    }

    /** The mutable, ordered reference list for a feature (created on first access). */
    public List<ModelElementId> references(String feature) {
        return references.computeIfAbsent(feature, k -> new ArrayList<>());
    }

    public Map<String, Object> attributes() {
        return attributes;
    }

    public Map<String, List<ModelElementId>> allReferences() {
        return references;
    }

    /** A deep, independent copy (embedded elements must not alias live state). */
    public ModelElement deepCopy() {
        ModelElement copy = new ModelElement(id, type);
        copy.attributes.putAll(attributes);
        for (Map.Entry<String, List<ModelElementId>> e : references.entrySet()) {
            copy.references.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        return copy;
    }

    /**
     * References with empty lists are equivalent to absent references — clearing a
     * reference must leave an element equal to one that never had it. This view
     * normalizes that for equality.
     */
    private Map<String, List<ModelElementId>> nonEmptyReferences() {
        Map<String, List<ModelElementId>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<ModelElementId>> e : references.entrySet()) {
            if (!e.getValue().isEmpty()) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ModelElement m
                && m.id.equals(id)
                && Objects.equals(m.type, type)
                && m.attributes.equals(attributes)
                && m.nonEmptyReferences().equals(nonEmptyReferences());
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, type, attributes, nonEmptyReferences());
    }

    @Override
    public String toString() {
        return "ModelElement(" + id + ", type=" + type + ", attrs=" + attributes
                + ", refs=" + references + ")";
    }
}
