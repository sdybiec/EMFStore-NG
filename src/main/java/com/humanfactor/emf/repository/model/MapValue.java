package com.humanfactor.emf.repository.model;

import java.io.Serializable;
import java.util.Objects;

/**
 * The value side of one entry in a map-valued feature (an EMF {@code EMap}; spec §4.1).
 *
 * <p>A map entry is a {@code key → value} pair. The <b>key</b> is always a datatype value
 * (a scalar {@code Object}), held directly as the key of {@link ModelElement#mapValues};
 * EObject-keyed maps are a documented non-goal. The <b>value</b> is this cell, and it is a
 * tagged union of exactly one of:
 *
 * <ul>
 *   <li>a {@linkplain #datatype() datatype} value — a scalar, as an attribute holds; or
 *   <li>a {@linkplain #reference() reference} to another element — a {@link ModelElementId},
 *       as a reference holds (used when the map-entry's value feature is a reference or a
 *       containment, so the referenced/contained element lives in the project graph).
 * </ul>
 *
 * <p>Immutable and {@link Serializable}, so an operation may carry it as an old/new value.
 */
public record MapValue(ModelElementId reference, Object datatype) implements Serializable {

    private static final long serialVersionUID = 1L;

    /** A value that references (or contains) another element. */
    public static MapValue ref(ModelElementId id) {
        return new MapValue(Objects.requireNonNull(id, "id"), null);
    }

    /** A datatype (scalar) value, which may be {@code null}. */
    public static MapValue datatype(Object value) {
        return new MapValue(null, value);
    }

    /** True if this value references another element rather than holding a datatype. */
    public boolean isReference() {
        return reference != null;
    }
}
