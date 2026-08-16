package com.humanfactor.emf.repository.merge;

import java.util.HashSet;
import java.util.Set;

/**
 * The features whose concurrent single-valued writes converge by <b>time-based last-writer-wins</b> (ADR 0009 Tier B):
 * the later commit's value is kept, with no surfaced conflict. The sibling of {@link FeatureJoins} — one declares a
 * feature converged by a value {@linkplain JoinSemilattice join} (Tier A), the other by commit time (Tier B) — consumed
 * by {@link TimeBasedLwwPolicy}. {@link #none()} declares nothing, so every feature keeps normal conflict handling.
 */
public interface LwwFeatures {

    /** Whether {@code feature}'s concurrent writes are resolved by last-writer-wins on commit time. */
    boolean isLastWriterWins(String feature);

    /** The neutral registry: no feature is last-writer-wins. */
    static LwwFeatures none() {
        return feature -> false;
    }

    static Builder builder() {
        return new Builder();
    }

    /** Declarative builder keyed by feature name. */
    final class Builder {
        private final Set<String> features = new HashSet<>();

        /** Declares {@code feature} resolved by last-writer-wins on commit time. */
        public Builder feature(String feature) {
            features.add(feature);
            return this;
        }

        public LwwFeatures build() {
            Set<String> byName = Set.copyOf(features);
            return byName::contains;
        }
    }
}
