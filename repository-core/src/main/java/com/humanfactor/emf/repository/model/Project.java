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

    /**
     * Visits every element <b>for reading</b>, in unspecified order. The visitor must not retain or mutate what
     * it is handed.
     *
     * <p>Exists for the two consumers that want every element and no lookups — the state digest and the version
     * encoder — and for one implementation that cannot serve them through {@link #element} without undoing
     * itself. A project backed by a stored snapshot's bytes decodes an element on demand and has to <em>keep</em>
     * the one it hands out, because an operation mutates the element it is given in place; so a whole-project walk
     * through {@code element} would make the whole project resident, which is the cost such a project exists to
     * avoid (ADR 0017 §4.4).
     *
     * <p>The default is the obvious walk and is correct for every eager implementation. An implementation that
     * decodes on demand overrides it so that a read-only walk stays read-only.
     */
    default void forEachElement(java.util.function.Consumer<ModelElement> visitor) {
        for (ModelElementId id : elementIds()) {
            visitor.accept(element(id));
        }
    }

    /** A deep, independent copy of the whole project state (for snapshots, §4.3). */
    Project copy();
}
