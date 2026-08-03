package com.humanfactor.emf.repository.history;

/**
 * Aggregate counts of the operations in a change set (spec §6.3, §11). Primitive kinds
 * are counted over the flattened operation tree; {@code composites} counts composite
 * nodes at any nesting level.
 */
public record ChangeSummary(int primitives, int creates, int deletes,
                            int attributeChanges, int referenceChanges, int composites) {

    public static ChangeSummary empty() {
        return new ChangeSummary(0, 0, 0, 0, 0, 0);
    }

    /** Element-count total = primitive operations. */
    public int total() {
        return primitives;
    }
}
