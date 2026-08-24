package com.humanfactor.emf.repository.web.proto;

/**
 * The minimal operation-model surface the reservation slice pattern-matches against — a stand-in for
 * {@code com.humanfactor.emf.repository.operation.AbstractOperation} and its subtypes. In the real core these are
 * a deep hierarchy (many of them {@code record}s); the prototype keeps just enough shape to exercise the three
 * {@code instanceof} pattern-match sites in {@link OppositeReservations}. Down-levelling the *real* hierarchy is the
 * transitive cost this probe names but does not pay.
 */
public interface Operation {

    /** The element this operation edits (the reservation owner). */
    ModelElementId modelElementId();
}
