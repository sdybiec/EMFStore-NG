package com.humanfactor.emf.repository.model;

/**
 * The attributed containment graph that a set of operations transforms (spec §4.1) —
 * the algebra's set {@code M}. Operations act on a {@code Project} by resolving an
 * element by {@link ModelElementId} and mutating it.
 *
 * <p>This is the seam between the metamodel-agnostic operation algebra and any
 * concrete backing store: {@link InMemoryProject} is the reference implementation;
 * an EMF-resource-backed implementation binds the same interface later.
 */
public interface Project {

    /** Whether an element with the given id is present. */
    boolean contains(ModelElementId id);

    /** The element for an id, or {@code null} if absent. */
    ModelElement element(ModelElementId id);

    /** Adds (or replaces) an element. */
    void addElement(ModelElement element);

    /** Removes an element if present; a no-op otherwise. */
    void removeElement(ModelElementId id);

    /** A snapshot of the current element ids (safe to iterate while mutating). */
    Iterable<ModelElementId> elementIds();

    /**
     * A monotonic counter that changes whenever the set of element ids changes — i.e. an element is added or
     * removed (a pure attribute or reference edit leaves it untouched). Cheap ({@code O(1)}): it exists so a
     * consumer that indexes the id set (e.g. the reserved-structure overlay) can cheaply tell whether its index
     * is still valid, regardless of <em>which</em> code path mutated the project — a local edit, a replayed
     * server update, or a merge all move it. The value itself is opaque; only equality across two reads is
     * meaningful.
     */
    long structuralVersion();

    /** A deep, independent copy of the whole project state (for snapshots, §4.3). */
    Project copy();
}
