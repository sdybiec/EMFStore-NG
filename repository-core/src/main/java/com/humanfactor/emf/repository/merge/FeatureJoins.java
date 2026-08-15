package com.humanfactor.emf.repository.merge;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Per-feature join semantics: the features whose concurrent writes converge by a {@link JoinSemilattice} rather than
 * raising a merge decision (ADR 0009, design sketch {@code docs/design/join-merge-policy-seam.md}). Deliberately shaped
 * like {@link com.humanfactor.emf.repository.conflict.FeatureConflictPolicy} so the two read as siblings — one declares
 * <em>how a feature conflicts</em>, the other <em>how it converges</em>.
 *
 * <p>Lookups are by feature name — the identifier an operation already carries
 * ({@code FeatureOperation.featureName()}). {@link #none()} declares nothing, so every feature keeps normal conflict
 * handling.
 */
public interface FeatureJoins {

    /**
     * The join for {@code feature}, or empty when the feature is not join-merged (the default — the feature's
     * concurrent writes are handled by the normal conflict/merge path).
     */
    Optional<JoinSemilattice<Object>> joinFor(String feature);

    /** The neutral registry: no feature is join-merged. */
    static FeatureJoins none() {
        return feature -> Optional.empty();
    }

    static Builder builder() {
        return new Builder();
    }

    /** Declarative builder keyed by feature name. */
    final class Builder {
        private final Map<String, JoinSemilattice<Object>> joins = new HashMap<>();

        /**
         * Declares {@code feature} converged by {@code join} — its concurrent writes reconcile with no surfaced
         * conflict. The join must be lawful (commutative/associative/idempotent); for Tier-A resolution it must also
         * select a side (see {@link JoinMergePolicy}).
         */
        @SuppressWarnings("unchecked")
        public <V> Builder join(String feature, JoinSemilattice<V> join) {
            joins.put(feature, (JoinSemilattice<Object>) join);
            return this;
        }

        public FeatureJoins build() {
            Map<String, JoinSemilattice<Object>> byFeature = Map.copyOf(joins);
            return feature -> Optional.ofNullable(byFeature.get(feature));
        }
    }
}
