package com.humanfactor.emf.repository.merge;

import java.util.Comparator;
import java.util.Objects;

/**
 * Ready-made lawful {@link JoinSemilattice}s for the common register shapes (ADR 0009 Tier A). Each is
 * commutative/associative/idempotent and {@linkplain JoinSemilattice#selectsaSide selects a side}, so
 * {@link JoinMergePolicy} can converge the feature within today's {@link MergeChoice} vocabulary — no core change.
 */
public final class JoinSemilattices {

    private JoinSemilattices() {
    }

    /** The greater of two values by their natural order — a grow-only max register (e.g. a monotonically-rising rank). */
    public static <V extends Comparable<? super V>> JoinSemilattice<V> max() {
        return max(Comparator.naturalOrder());
    }

    /** The greater of two values by {@code order} — a max register whose "latest wins" is defined by that order. */
    public static <V> JoinSemilattice<V> max(Comparator<? super V> order) {
        Objects.requireNonNull(order, "order");
        return (a, b) -> order.compare(a, b) >= 0 ? a : b;
    }

    /** The lesser of two values by their natural order — a shrink-only min register. */
    public static <V extends Comparable<? super V>> JoinSemilattice<V> min() {
        return min(Comparator.naturalOrder());
    }

    /** The lesser of two values by {@code order} — a min register. */
    public static <V> JoinSemilattice<V> min(Comparator<? super V> order) {
        Objects.requireNonNull(order, "order");
        return (a, b) -> order.compare(a, b) <= 0 ? a : b;
    }

    /** Logical OR — a grow-only boolean flag that latches to {@code true} once any replica sets it (a "seen"/"done" bit). */
    public static JoinSemilattice<Boolean> booleanOr() {
        return (a, b) -> a || b;
    }

    /** Logical AND — a boolean flag that latches to {@code false} once any replica clears it (an "all-ready" gate). */
    public static JoinSemilattice<Boolean> booleanAnd() {
        return (a, b) -> a && b;
    }
}
