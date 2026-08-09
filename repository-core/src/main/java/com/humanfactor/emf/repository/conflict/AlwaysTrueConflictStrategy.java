package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.operation.AbstractOperation;

/**
 * The simplest valid strategy (spec §8.3): every pair of operations hard-conflicts and
 * every operation requires every other. Correct but maximally coarse — the baseline the
 * fine-grained strategy is compared against.
 */
public final class AlwaysTrueConflictStrategy implements ConflictDetectionStrategy {

    @Override
    public Severity conflicts(AbstractOperation a, AbstractOperation b) {
        return a == b ? Severity.NONE : Severity.HARD;
    }

    @Override
    public boolean requires(AbstractOperation a, AbstractOperation b) {
        return a != b;
    }
}
