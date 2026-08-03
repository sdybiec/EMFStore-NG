package com.humanfactor.emf.repository.merge;

/**
 * Default headless policy (spec §3.2): abort the merge as soon as a hard-conflict
 * decision must be made. Non-interactive clients then surface the conflict for a human
 * to resolve, rather than guessing.
 */
public final class AbortOnHardConflictPolicy implements HeadlessMergePolicy {

    @Override
    public MergeChoice decide(Decision decision) {
        throw new MergeAbortedException("hard conflict requires interactive resolution: "
                + decision.localOperations().size() + " local vs "
                + decision.incomingOperations().size() + " incoming operations");
    }
}
