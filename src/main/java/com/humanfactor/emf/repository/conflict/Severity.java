package com.humanfactor.emf.repository.conflict;

/**
 * Conflict severity level (spec §8.5). Only {@link #HARD} conflicts require interactive
 * merging; {@link #SOFT} conflicts are auto-merged with a warning; {@link #NONE} means
 * the two operations do not conflict.
 */
public enum Severity {

    NONE, SOFT, HARD;

    public boolean isConflict() {
        return this != NONE;
    }

    /** The stronger of two severities. */
    public static Severity max(Severity a, Severity b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
