package com.humanfactor.emf.repository.model;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Stable, immutable, globally-unique identifier of a {@link ModelElement} (spec §4.1).
 *
 * <p>Ids are client-assignable offline (a fresh {@link #create()} needs no server
 * coordination), never reused or reassigned, and survive commits, checkouts,
 * partitions and metamodel migrations. Where an evolution step must derive a new
 * element's id deterministically (spec §13.5, Appendix B), use
 * {@link #deriveFrom(ModelElementId, String)} so every party mints the same id.
 */
public final class ModelElementId implements Serializable {

    private static final long serialVersionUID = 1L;

    private final String id;

    private ModelElementId(String id) {
        this.id = id;
    }

    /** A fresh, random, globally-unique id (default scheme: random UUID). */
    public static ModelElementId create() {
        return new ModelElementId(UUID.randomUUID().toString());
    }

    /** Wraps an existing id string (e.g. read from storage). */
    public static ModelElementId fromString(String id) {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("ModelElementId must be non-empty");
        }
        return new ModelElementId(id);
    }

    /**
     * Deterministically derives a new id from an existing one and a discriminator.
     * The same {@code (parent, discriminator)} always yields the same id — the
     * reproducibility that makes full-fidelity migration commute (spec §13.5).
     */
    @com.humanfactor.emf.repository.GwtIncompatible // UUID.nameUUIDFromBytes (MD5) — not exercised in the browser
    public static ModelElementId deriveFrom(ModelElementId parent, String discriminator) {
        String seed = parent.id + "/" + discriminator;
        return new ModelElementId(
                UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString());
    }

    public String value() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ModelElementId other && other.id.equals(id);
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
