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

    /**
     * The mutable, write-through, ordered list of datatype values for a many-valued attribute (spec §4.1) —
     * the datatype analogue of {@link #references}. Values are storable datatype scalars (strings, boxed
     * primitives, enum names, custom-datatype factory strings). Returns an empty list for an attribute with no
     * values; a default implementation is provided so metamodel-agnostic elements without multi-attribute
     * support need not override it.
     */
    default List<Object> attributeValues(String feature) {
        return new java.util.ArrayList<>();
    }

    /** The mutable, ordered reference list for a feature (write-through). */
    List<ModelElementId> references(String feature);

    /**
     * The mutable, write-through map (key → value) for a map-valued feature — an EMF
     * {@code EMap} (spec §4.1). Keys are datatype values, or a {@link ModelElementId} for an
     * EObject key; values are {@link MapValue} cells (datatype or reference). Iteration order is
     * insertion order. Returns an empty map for a
     * feature with no entries; a default implementation is provided so metamodel-agnostic
     * elements without map support need not override it.
     */
    default Map<Object, MapValue> mapValues(String feature) {
        return new java.util.LinkedHashMap<>();
    }

    /**
     * The mutable, write-through, ordered list of entries for a feature-map-valued feature — an EMF
     * {@code FeatureMap} (spec §4.1). Each {@link FeatureMapEntry} pairs a member-feature name with a value
     * cell (datatype or reference); order is significant and a member feature may repeat. Returns an empty
     * list for a feature with no entries; a default implementation is provided so metamodel-agnostic elements
     * without feature-map support need not override it.
     */
    default List<FeatureMapEntry> featureMap(String feature) {
        return new java.util.ArrayList<>();
    }

    /** A read view of the set attributes. */
    Map<String, Object> attributes();

    /** A read view of the references by feature. */
    Map<String, List<ModelElementId>> allReferences();

    /** A read view of the map-valued features by feature name (may be empty). */
    default Map<String, Map<Object, MapValue>> allMaps() {
        return new java.util.LinkedHashMap<>();
    }

    /** A read view of the feature-map-valued features by feature name (may be empty). */
    default Map<String, List<FeatureMapEntry>> allFeatureMaps() {
        return new java.util.LinkedHashMap<>();
    }

    /** A read view of the many-valued attributes by feature name (may be empty). */
    default Map<String, List<Object>> allMultiAttributes() {
        return new java.util.LinkedHashMap<>();
    }

    /** A deep, independent, serializable copy (embedded elements must not alias live state). */
    ModelElement deepCopy();

    /** Creates the default in-memory element. */
    static ModelElement create(ModelElementId id, String type) {
        return new InMemoryModelElement(id, type);
    }
}
