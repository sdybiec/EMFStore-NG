package com.humanfactor.emf.repository.web.proto;

/**
 * Conflict severity — copied verbatim from the real {@code conflict.Severity}, which is already Java-8-clean (a plain
 * enum). {@link #label()} is added here to carry the <b>switch-expression → classic-switch</b> down-level example.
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

    /*
     * DOWN-LEVEL — switch expression (Java 14) → classic switch statement.
     * Original form, rejected by J2CL 0.22.0 with "switch expressions are not supported in -source 8":
     *
     *     return switch (this) {
     *         case NONE -> "none";
     *         case SOFT -> "soft (auto-merge, warn)";
     *         case HARD -> "hard (interactive)";
     *     };
     *
     * The classic switch below is behaviourally identical (the enum is exhaustive; default guards a future constant).
     */
    public String label() {
        switch (this) {
            case NONE:
                return "none";
            case SOFT:
                return "soft (auto-merge, warn)";
            case HARD:
                return "hard (interactive)";
            default:
                throw new IllegalStateException("unreachable severity: " + this);
        }
    }
}
