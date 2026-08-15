package com.humanfactor.emf.repository.merge;

/**
 * A bounded join-semilattice over values of type {@code V}: the least-upper-bound merge of a state-based CRDT (CvRDT),
 * used to converge concurrent writes to a feature with no surfaced conflict (ADR 0009, design sketch
 * {@code docs/design/join-merge-policy-seam.md}).
 *
 * <p>{@link #join} MUST obey the three semilattice laws, which are exactly what make replica convergence independent of
 * the order and multiplicity in which concurrent updates arrive:
 * <ul>
 *   <li><b>commutative</b> — {@code join(a, b).equals(join(b, a))};</li>
 *   <li><b>associative</b> — {@code join(a, join(b, c)).equals(join(join(a, b), c))};</li>
 *   <li><b>idempotent</b> — {@code join(a, a).equals(a)}.</li>
 * </ul>
 * A feature merged by a lawful join never needs a surfaced conflict: any two concurrent values reconcile to a single
 * deterministic result.
 *
 * <p><b>Tier-A scope (this release).</b> {@link JoinMergePolicy} resolves a decision within the existing binary
 * {@link MergeChoice} vocabulary, so it can only apply a join whose result {@linkplain #selectsaSide is one of the two
 * operands} — a <em>register</em> (a total- or side-collapsing order: max, min, boolean-OR, …). A value-synthesizing
 * join (set union, counter) produces a third value and is out of reach until the resolution vocabulary is widened; the
 * policy detects that case and delegates rather than mis-resolving.
 *
 * @param <V> the feature's value type.
 */
@FunctionalInterface
public interface JoinSemilattice<V> {

    /** The least upper bound of {@code a} and {@code b}. Must be commutative, associative, and idempotent. */
    V join(V a, V b);

    /**
     * Whether {@code join(a, b)} equals one of the operands — i.e. this feature is a register resolvable by a
     * side-choice, within {@link JoinMergePolicy}'s reach. Registers (total-order lattices) always return {@code true};
     * value-synthesizing joins return {@code false} when the two operands are incomparable.
     */
    default boolean selectsaSide(V a, V b) {
        V j = join(a, b);
        return j != null && (j.equals(a) || j.equals(b));
    }
}
