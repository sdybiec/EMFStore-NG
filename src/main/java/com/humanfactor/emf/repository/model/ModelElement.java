package com.humanfactor.emf.repository.model;

import java.util.List;
import java.util.Map;

/**
 * A node of the model graph (spec §4.1): a typed element identified by a
 * {@link ModelElementId}, holding attribute values and references to other nodes.
 *
 * <p>References are exposed uniformly as ordered, mutable lists keyed by feature name; a
 * single-valued reference is a list of size 0 or 1. Operations edit an element only
 * through this interface, so the same operation applies to an in-memory element
 * ({@link InMemoryModelElement}) or a write-through EMF-backed one (the {@code emf} layer).
 */
public interface ModelElement {

    ModelElementId id();

    /** Metamodel type (EClass name); may be null in metamodel-agnostic tests. */
    String type();

    Object getAttribute(String feature);

    /** Sets (or, with {@code null}, clears) an attribute value. */
    void setAttribute(String feature, Object value);

    /** The mutable, ordered reference list for a feature (write-through). */
    List<ModelElementId> references(String feature);

    /** A read view of the set attributes. */
    Map<String, Object> attributes();

    /** A read view of the references by feature. */
    Map<String, List<ModelElementId>> allReferences();

    /** A deep, independent, serializable copy (embedded elements must not alias live state). */
    ModelElement deepCopy();

    /** Creates the default in-memory element. */
    static ModelElement create(ModelElementId id, String type) {
        return new InMemoryModelElement(id, type);
    }
}
