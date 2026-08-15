package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.merge.FeatureJoins;
import com.humanfactor.emf.repository.merge.JoinSemilattice;

import java.util.Map;

/**
 * The register-convergence kinds a user can declare for a feature (ADR&nbsp;0009 Tier&nbsp;A) — the persistable,
 * UI-facing vocabulary that names a lawful {@link JoinSemilattice}. Declaring a feature with one of these means its
 * concurrent writes converge automatically by the join instead of raising a merge decision:
 * {@link com.humanfactor.emf.repository.merge.JoinMergePolicy} takes the joined side ahead of the project's conflict
 * policy.
 *
 * <p>Each kind is a lawful register (commutative/associative/idempotent, and its join always selects one side), so it
 * fits Tier A with no core change. {@link #MAX}/{@link #MIN} require the feature's values to be mutually
 * {@link Comparable}; {@link #OR}/{@link #AND} require {@link Boolean} values — the declarer takes that responsibility,
 * exactly as {@code FeatureConflictPolicy.unordered(...)} trusts the declarer that reordering is a no-op.
 */
public enum RegisterJoin {

    /** Keep the greater value — a grow-only max register (e.g. a monotonically-rising priority or version counter). */
    MAX("Keep the greater value (max)", (a, b) -> naturalCompare(a, b) >= 0 ? a : b),

    /** Keep the lesser value — a shrink-only min register. */
    MIN("Keep the lesser value (min)", (a, b) -> naturalCompare(a, b) <= 0 ? a : b),

    /** Keep true if either side set it — a boolean flag that latches on (a "seen"/"done" bit). */
    OR("Keep true if either side is true (or)", (a, b) -> (Boolean) a || (Boolean) b),

    /** Keep true only when both sides agree — a boolean gate that latches off. */
    AND("Keep true only if both are true (and)", (a, b) -> (Boolean) a && (Boolean) b);

    private final String label;
    private final JoinSemilattice<Object> semilattice;

    RegisterJoin(String label, JoinSemilattice<Object> semilattice) {
        this.label = label;
        this.semilattice = semilattice;
    }

    /** A short human-readable description for a menu or a table cell. */
    public String label() {
        return label;
    }

    /** The lawful semilattice this kind declares. */
    public JoinSemilattice<Object> semilattice() {
        return semilattice;
    }

    /** Builds a {@link FeatureJoins} registry from a feature&nbsp;→&nbsp;kind map (the source the workbench persists). */
    public static FeatureJoins toFeatureJoins(Map<String, RegisterJoin> declarations) {
        FeatureJoins.Builder builder = FeatureJoins.builder();
        declarations.forEach((feature, join) -> builder.join(feature, join.semilattice()));
        return builder.build();
    }

    /** Parses a persisted kind name, or {@code null} when it is absent or unknown (a forward-compat tolerant read). */
    public static RegisterJoin parse(String name) {
        if (name == null) {
            return null;
        }
        try {
            return valueOf(name);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static int naturalCompare(Object a, Object b) {
        return ((Comparable<Object>) a).compareTo(b); // MAX/MIN require mutually-comparable values (declarer's contract)
    }
}
