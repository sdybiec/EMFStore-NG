package com.humanfactor.emf.repository.model;

/**
 * A reference list that can move one of its values in a single change, rather than by a remove and an add.
 *
 * <p>For a neutral list the two are the same. For a live EMF list over a bidirectional reference they are not: a
 * remove and an add each write the opposite end too, so a reorder of one end detached the element from the other end
 * and appended it back at its end — reordering a list nobody touched. A live model's many-valued reference list
 * implements this with {@code EList.move}, which writes neither end's opposite (design ledger, 2026-12-09).
 */
public interface ReorderableList {

    /** Moves the value at {@code from} to {@code to}, both indices in the list as it stands. */
    void reorder(int to, int from);
}
