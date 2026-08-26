package com.humanfactor.emf.repository.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Default in-memory {@link ModelElement}. Serializable so operations can embed created/
 * deleted elements and persist them (spec §4.2, §14.2). Value-equal to any
 * {@link ModelElement} with the same id, type, attributes, and non-empty references.
 *
 * <p><b>Storage is allocated lazily.</b> An element carries five kinds of feature — attributes, references,
 * map-valued features, feature maps, many-valued attributes — and a typical element uses one. Allocating a
 * {@link LinkedHashMap} for each at construction made the empty ones <b>43% of a model's retained heap</b>
 * (measured by {@code RepresentationMemoryBenchmark} in {@code vellum-sdk-emf-sample}), which is paid by every
 * client holding a model: the workbench, a read-only follower, the server's snapshot cache. Each field is now
 * {@code null} until something is actually put in it.
 *
 * <p>{@code null} therefore means "no feature of this kind is set", and the read accessors present that as an
 * empty map — which is exactly what {@link ModelElement}'s own defaults return, and what the interface's "a read
 * view" contract allows. Callers must not mutate what the {@code all*} accessors hand back; every call site in
 * the repository only reads, and an immutable empty map now enforces that for the absent case.
 */
public final class InMemoryModelElement implements ModelElement, Serializable {

    private static final long serialVersionUID = 1L;

    private final ModelElementId id;
    private final String type;

    // All five are null until first written. This also subsumes the older concern that a stream predating the
    // map / feature-map / multi-attribute fields deserializes them as null: null is now the valid empty state,
    // so no readObject repair is needed and none is defined.
    private Map<String, Object> attributes;
    private Map<String, List<ModelElementId>> references;
    private Map<String, Map<Object, MapValue>> maps;
    private Map<String, List<FeatureMapEntry>> featureMaps;
    private Map<String, List<Object>> multiAttributes;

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
        return attributes == null ? null : attributes.get(feature);
    }

    @Override
    public void setAttribute(String feature, Object value) {
        if (value == null) {
            if (attributes != null) {
                attributes.remove(feature); // never allocates just to clear something that was never set
            }
        } else {
            if (attributes == null) {
                attributes = new LinkedHashMap<>();
            }
            attributes.put(feature, value);
        }
    }

    @Override
    public List<ModelElementId> references(String feature) {
        if (references == null) {
            references = new LinkedHashMap<>();
        }
        return references.computeIfAbsent(feature, k -> new ArrayList<>());
    }

    @Override
    public Map<Object, MapValue> mapValues(String feature) {
        if (maps == null) {
            maps = new LinkedHashMap<>();
        }
        return maps.computeIfAbsent(feature, k -> new LinkedHashMap<>());
    }

    @Override
    public List<FeatureMapEntry> featureMap(String feature) {
        if (featureMaps == null) {
            featureMaps = new LinkedHashMap<>();
        }
        return featureMaps.computeIfAbsent(feature, k -> new ArrayList<>());
    }

    @Override
    public List<Object> attributeValues(String feature) {
        if (multiAttributes == null) {
            multiAttributes = new LinkedHashMap<>();
        }
        return multiAttributes.computeIfAbsent(feature, k -> new ArrayList<>());
    }

    @Override
    public Map<String, Object> attributes() {
        return attributes == null ? Collections.emptyMap() : attributes;
    }

    @Override
    public Map<String, List<ModelElementId>> allReferences() {
        return references == null ? Collections.emptyMap() : references;
    }

    @Override
    public Map<String, Map<Object, MapValue>> allMaps() {
        return maps == null ? Collections.emptyMap() : maps;
    }

    @Override
    public Map<String, List<FeatureMapEntry>> allFeatureMaps() {
        return featureMaps == null ? Collections.emptyMap() : featureMaps;
    }

    @Override
    public Map<String, List<Object>> allMultiAttributes() {
        return multiAttributes == null ? Collections.emptyMap() : multiAttributes;
    }

    @Override
    public InMemoryModelElement deepCopy() {
        InMemoryModelElement copy = new InMemoryModelElement(id, type);
        if (attributes != null) {
            copy.attributes = new LinkedHashMap<>(attributes);
        }
        if (references != null) {
            copy.references = new LinkedHashMap<>();
            for (Map.Entry<String, List<ModelElementId>> e : references.entrySet()) {
                copy.references.put(e.getKey(), new ArrayList<>(e.getValue()));
            }
        }
        if (maps != null) {
            copy.maps = new LinkedHashMap<>();
            for (Map.Entry<String, Map<Object, MapValue>> e : maps.entrySet()) {
                copy.maps.put(e.getKey(), new LinkedHashMap<>(e.getValue())); // MapValue is immutable
            }
        }
        if (featureMaps != null) {
            copy.featureMaps = new LinkedHashMap<>();
            for (Map.Entry<String, List<FeatureMapEntry>> e : featureMaps.entrySet()) {
                copy.featureMaps.put(e.getKey(), new ArrayList<>(e.getValue())); // FeatureMapEntry is immutable
            }
        }
        if (multiAttributes != null) {
            copy.multiAttributes = new LinkedHashMap<>();
            for (Map.Entry<String, List<Object>> e : multiAttributes.entrySet()) {
                copy.multiAttributes.put(e.getKey(), new ArrayList<>(e.getValue())); // datatype values immutable
            }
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

    /** Empty maps are equivalent to absent map features (for equality). */
    static Map<String, Map<Object, MapValue>> nonEmptyMaps(ModelElement element) {
        Map<String, Map<Object, MapValue>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<Object, MapValue>> e : element.allMaps().entrySet()) {
            if (!e.getValue().isEmpty()) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /** Empty feature maps are equivalent to absent feature-map features (for equality). */
    static Map<String, List<FeatureMapEntry>> nonEmptyFeatureMaps(ModelElement element) {
        Map<String, List<FeatureMapEntry>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<FeatureMapEntry>> e : element.allFeatureMaps().entrySet()) {
            if (!e.getValue().isEmpty()) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /** Empty multi-attributes are equivalent to absent many-valued attributes (for equality). */
    static Map<String, List<Object>> nonEmptyMultiAttributes(ModelElement element) {
        Map<String, List<Object>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<Object>> e : element.allMultiAttributes().entrySet()) {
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
                && attributes().equals(m.attributes())
                && nonEmptyReferences(this).equals(nonEmptyReferences(m))
                && nonEmptyMaps(this).equals(nonEmptyMaps(m))
                && nonEmptyFeatureMaps(this).equals(nonEmptyFeatureMaps(m))
                && nonEmptyMultiAttributes(this).equals(nonEmptyMultiAttributes(m));
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, type, attributes(), nonEmptyReferences(this),
                nonEmptyMaps(this), nonEmptyFeatureMaps(this), nonEmptyMultiAttributes(this));
    }

    /**
     * Renders through the same non-empty filtering {@link #equals} uses, so two elements that compare equal also
     * print the same. Without it a feature whose list was allocated and then emptied shows up as {@code refs=
     * {friends=[]}} beside an identical element's {@code refs={}} — a difference that reads, in a diagnostic, as
     * a difference in the model.
     */
    @Override
    public String toString() {
        Map<String, Map<Object, MapValue>> maps = nonEmptyMaps(this);
        Map<String, List<FeatureMapEntry>> featureMaps = nonEmptyFeatureMaps(this);
        Map<String, List<Object>> multiAttributes = nonEmptyMultiAttributes(this);
        return "ModelElement(" + id + ", type=" + type + ", attrs=" + attributes()
                + ", refs=" + nonEmptyReferences(this) + (maps.isEmpty() ? "" : ", maps=" + maps)
                + (featureMaps.isEmpty() ? "" : ", featureMaps=" + featureMaps)
                + (multiAttributes.isEmpty() ? "" : ", multiAttrs=" + multiAttributes) + ")";
    }
}
