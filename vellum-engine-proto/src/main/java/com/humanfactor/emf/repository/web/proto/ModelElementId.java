package com.humanfactor.emf.repository.web.proto;

/**
 * A stable model-element id — a minimal Java-8 value class for the prototype. The real
 * {@code com.humanfactor.emf.repository.model.ModelElementId} is already a Java-8-shaped final class (no record
 * syntax), so it down-levels for free; the only J2CL concern there is JRE emulation (its {@code UUID.randomUUID()}
 * / {@code MessageDigest} minting isn't in J2CL's emulated JRE), which is a separate axis from the language level
 * this probe measures. Here the id is an opaque string so the slice stays about idioms, not JRE surface.
 */
public final class ModelElementId {

    private final String id;

    private ModelElementId(String id) {
        this.id = id;
    }

    public static ModelElementId of(String id) {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("ModelElementId must be non-empty");
        }
        return new ModelElementId(id);
    }

    public String value() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ModelElementId)) {
            return false;
        }
        return id.equals(((ModelElementId) o).id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return id;
    }
}
