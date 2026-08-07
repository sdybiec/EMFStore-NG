package com.humanfactor.emf.repository.conflict;

import java.util.List;

/**
 * One claim an operation lays on model state — the open unit of the reservation vocabulary (spec §8.3, EMFStore's
 * {@code ReservationSet}). Unlike a fixed struct of dimensions, a reservation is a first-class object that carries
 * <em>its own</em> conflict semantics, so a new kind of claim is added by implementing this interface and a
 * {@link ReservationContributor} — no change to the detector or a central resolver.
 *
 * <p>Two operations conflict where their reservations do: {@link ReservationConflictDetector} intersects the two
 * operations' reservations and takes the worst {@link #conflictsWith}. {@link #keys()} feeds the O(n) candidate
 * index — a sound over-approximation, so two ops whose reservations share no key cannot conflict (spec §8.2).
 */
public interface Reservation {

    /**
     * The severity at which this reservation conflicts with {@code other} — {@link Severity#NONE} when they are
     * unrelated (typically a different reservation type or a different target). Must be symmetric with
     * {@code other.conflictsWith(this)} so the verdict does not depend on operand order.
     */
    Severity conflictsWith(Reservation other);

    /** Index keys for candidacy: two operations whose reservation key sets are disjoint cannot conflict. */
    List<Object> keys();
}
