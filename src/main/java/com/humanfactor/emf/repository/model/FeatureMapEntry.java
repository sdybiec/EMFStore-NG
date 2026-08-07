package com.humanfactor.emf.repository.model;

import java.io.Serializable;
import java.util.Objects;

/**
 * One entry of a feature-map-valued feature — an EMF {@code FeatureMap} (spec §4.1). A feature map is an
 * <b>ordered</b> list of entries; each entry pairs a <b>member feature</b> (by name — the concrete feature
 * this position belongs to, e.g. {@code borrowedBooks} or {@code returnedBooks} within a {@code books} group)
 * with a <b>value</b>.
 *
 * <p>The value is a {@link MapValue} cell — a {@linkplain MapValue#datatype datatype} scalar (for an attribute
 * member) or a {@linkplain MapValue#ref reference} to another element (for a reference/containment member) —
 * the same datatype-or-reference union a map cell uses. Unlike a map, the discriminator is the <em>feature
 * name</em> (repeatable, order-significant), not a key.
 *
 * <p>Immutable and {@link Serializable}, so an operation may carry it as an added/removed entry.
 */
public record FeatureMapEntry(String feature, MapValue value) implements Serializable {

    private static final long serialVersionUID = 1L;

    public FeatureMapEntry {
        Objects.requireNonNull(feature, "feature");
        Objects.requireNonNull(value, "value");
    }

    /** An entry whose member feature holds a datatype (scalar) value, which may be {@code null}. */
    public static FeatureMapEntry datatype(String feature, Object value) {
        return new FeatureMapEntry(feature, MapValue.datatype(value));
    }

    /** An entry whose member feature references (or contains) another element. */
    public static FeatureMapEntry ref(String feature, ModelElementId id) {
        return new FeatureMapEntry(feature, MapValue.ref(id));
    }

    /** True if this entry's value references another element rather than holding a datatype. */
    public boolean isReference() {
        return value.isReference();
    }
}
