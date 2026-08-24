package com.humanfactor.emf.repository.web.proto;

/** Static helpers for {@link Reservation} — holds the helper extracted from the down-levelled private interface method. */
public final class Reservations {

    private Reservations() {
    }

    /** The helper that was a {@code private} method on {@link Reservation} in the Java 9+ form. */
    static boolean isHard(Reservation self, Reservation other) {
        return self.conflictsWith(other) == Severity.HARD;
    }
}
