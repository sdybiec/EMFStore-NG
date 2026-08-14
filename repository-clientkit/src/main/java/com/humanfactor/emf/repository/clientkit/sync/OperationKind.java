package com.humanfactor.emf.repository.clientkit.sync;

/**
 * The semantic kind of a change operation, for the commit/update/merge/history trees (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2) — what an icon and a verb key off. Metamodel-agnostic: it is derived
 * from the operation's <em>type</em> ({@link OperationKinds#classify}), not from any concrete model. A UI maps each
 * kind to an icon (and, later, a verb); the classification itself is SWT-free and unit-tested here so the presentation
 * layer only chooses pixels.
 */
public enum OperationKind {
    /** An element was created. */
    CREATE,
    /** An element was deleted. */
    DELETE,
    /** A single-valued attribute or reference (or map entry) was set/unset. */
    SET,
    /** A value was added to a many-valued attribute/reference/feature-map. */
    ADD,
    /** A value was removed from a many-valued attribute/reference/feature-map. */
    REMOVE,
    /** A value was reordered within a many-valued feature. */
    MOVE,
    /** A composite grouping of sub-operations (e.g. a delete plus its cross-reference cleanup). */
    COMPOSITE,
    /** Anything not classified above. */
    OTHER
}
