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
    // Non-final so a stream predating these fields (an old Java-serialized blob) deserializes to null and is
    // then repaired in readObject, rather than resurrecting with no map / feature-map storage.
    private Map<String, Map<Object, MapValue>> maps = new LinkedHashMap<>();
    private Map<String, List<FeatureMapEntry>> featureMaps = new LinkedHashMap<>();
    private Map<String, List<Object>> multiAttributes = new LinkedHashMap<>();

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
    public Map<Object, MapValue> mapValues(String feature) {
        return maps.computeIfAbsent(feature, k -> new LinkedHashMap<>());
    }

    @Override
    public List<FeatureMapEntry> featureMap(String feature) {
        return featureMaps.computeIfAbsent(feature, k -> new ArrayList<>());
    }

    @Override
    public List<Object> attributeValues(String feature) {
        return multiAttributes.computeIfAbsent(feature, k -> new ArrayList<>());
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
    public Map<String, Map<Object, MapValue>> allMaps() {
        return maps;
    }

    @Override
    public Map<String, List<FeatureMapEntry>> allFeatureMaps() {
        return featureMaps;
    }

    @Override
    public Map<String, List<Object>> allMultiAttributes() {
        return multiAttributes;
    }

    @Override
    public InMemoryModelElement deepCopy() {
        InMemoryModelElement copy = new InMemoryModelElement(id, type);
        copy.attributes.putAll(attributes);
        for (Map.Entry<String, List<ModelElementId>> e : references.entrySet()) {
            copy.references.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        for (Map.Entry<String, Map<Object, MapValue>> e : maps.entrySet()) {
            copy.maps.put(e.getKey(), new LinkedHashMap<>(e.getValue())); // MapValue is immutable
        }
        for (Map.Entry<String, List<FeatureMapEntry>> e : featureMaps.entrySet()) {
            copy.featureMaps.put(e.getKey(), new ArrayList<>(e.getValue())); // FeatureMapEntry is immutable
        }
        for (Map.Entry<String, List<Object>> e : multiAttributes.entrySet()) {
            copy.multiAttributes.put(e.getKey(), new ArrayList<>(e.getValue())); // datatype values are immutable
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
                && attributes.equals(m.attributes())
                && nonEmptyReferences(this).equals(nonEmptyReferences(m))
                && nonEmptyMaps(this).equals(nonEmptyMaps(m))
                && nonEmptyFeatureMaps(this).equals(nonEmptyFeatureMaps(m))
                && nonEmptyMultiAttributes(this).equals(nonEmptyMultiAttributes(m));
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, type, attributes, nonEmptyReferences(this),
                nonEmptyMaps(this), nonEmptyFeatureMaps(this), nonEmptyMultiAttributes(this));
    }

    @Override
    public String toString() {
        return "ModelElement(" + id + ", type=" + type + ", attrs=" + attributes
                + ", refs=" + references + (maps.isEmpty() ? "" : ", maps=" + maps)
                + (featureMaps.isEmpty() ? "" : ", featureMaps=" + featureMaps)
                + (multiAttributes.isEmpty() ? "" : ", multiAttrs=" + multiAttributes) + ")";
    }

    /** Repairs {@code maps}/{@code featureMaps}/{@code multiAttributes} fields absent from an older stream. */
    @com.humanfactor.emf.repository.GwtIncompatible // Java serialization — not used in the browser
    private void readObject(java.io.ObjectInputStream in) throws java.io.IOException, ClassNotFoundException {
        in.defaultReadObject();
        if (maps == null) {
            maps = new LinkedHashMap<>();
        }
        if (featureMaps == null) {
            featureMaps = new LinkedHashMap<>();
        }
        if (multiAttributes == null) {
            multiAttributes = new LinkedHashMap<>();
        }
    }
}
