package com.humanfactor.emf.repository.web.proto;

import java.util.List;

/**
 * One claim an operation lays on model state — the open unit of the reservation vocabulary (real
 * {@code conflict.Reservation}). Kept here to carry the <b>private-interface-method → static-helper</b> down-level
 * on {@link #conflictsHard(Reservation)}.
 */
public interface Reservation {

    /** The severity at which this reservation conflicts with {@code other}; {@link Severity#NONE} when unrelated. */
    Severity conflictsWith(Reservation other);

    /** Index keys for candidacy: two operations whose reservation key sets are disjoint cannot conflict. */
    List<Object> keys();

    /*
     * DOWN-LEVEL — private interface method (Java 9) → package-private static helper.
     * Original form, rejected by J2CL 0.22.0 with "private interface methods are not supported in -source 8":
     *
     *     default boolean conflictsHard(Reservation other) { return isHard(other); }
     *     private boolean isHard(Reservation other) { return conflictsWith(other) == Severity.HARD; }
     *
     * The default method is retained (Java 8 allows default methods); its private helper moves to a static on
     * Reservations, called with `this`.
     */
    default boolean conflictsHard(Reservation other) {
        return Reservations.isHard(this, other);
    }
}
