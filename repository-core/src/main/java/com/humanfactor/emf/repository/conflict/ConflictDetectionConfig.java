package com.humanfactor.emf.repository.conflict;

/**
 * Runtime configuration of the conflict-detection strategy (spec §8.3): the strategy a
 * {@link ConflictDetector} uses can be swapped at runtime through this config.
 */
public final class ConflictDetectionConfig {

    private ConflictDetectionStrategy strategy;

    public ConflictDetectionConfig() {
        this(new FineGrainedConflictStrategy());
    }

    public ConflictDetectionConfig(ConflictDetectionStrategy strategy) {
        this.strategy = strategy;
    }

    public ConflictDetectionStrategy strategy() {
        return strategy;
    }

    public void setStrategy(ConflictDetectionStrategy strategy) {
        this.strategy = strategy;
    }
}
