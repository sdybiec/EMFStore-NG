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

    /**
     * Resolves a decision, optionally <em>synthesizing</em> operations rather than keeping a side (ADR 0009 Tier C).
     * The default wraps {@link #decide} as a choice-only {@link MergeResolution}, so a binary policy needs no change; a
     * value-synthesizing policy ({@link SynthesizingMergePolicy}) overrides this to return
     * {@link MergeResolution#synthesize}. May throw {@link MergeAbortedException} to abort the whole merge.
     */
    default MergeResolution resolve(Decision decision) {
        return MergeResolution.of(decide(decision));
    }

    /**
     * Whether a person answers this policy's decisions. {@code false} for every rule-based policy, which is the
     * default; an {@link InteractiveMergePolicy} answers for its prompt.
     *
     * <p>The {@link Merger} reads it for one rule only: a decision touching a project's settings is never settled
     * by a rule, so it is put to a person or the merge aborts with the workspace untouched (design note
     * {@code docs/design/reserved-settings-model.md}, "The merge rule for the settings themselves").
     */
    default boolean asksAPerson() {
        return false;
    }
}
