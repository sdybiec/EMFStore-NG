package com.humanfactor.emf.repository.merge;

/**
 * Resolves merge decisions without a user interface (spec §3.2), for non-interactive
 * clients (CLI, bots, CI). The interactive RCP merge UI implements the same seam by
 * asking the user.
 *
 * <p>Shipped policies: {@link AbortOnHardConflictPolicy} (default), {@link PreferLocalPolicy},
 * {@link PreferIncomingPolicy}, and {@link InteractiveMergePolicy} — which implements this same seam by
 * asking a per-decision prompt, the way an interactive merge UI resolves each conflict with the user.
 */
public interface HeadlessMergePolicy {

    /**
     * Chooses which side of a decision to keep. Implementations may throw
     * {@link MergeAbortedException} to abort the whole merge.
     */
    MergeChoice decide(Decision decision);
}
