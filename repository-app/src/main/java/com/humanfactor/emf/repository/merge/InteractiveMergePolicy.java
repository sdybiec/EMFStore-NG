package com.humanfactor.emf.repository.merge;

import java.util.ArrayList;
import java.util.List;

/**
 * The interactive counterpart to the headless policies (spec §9.1): instead of one fixed rule for the
 * whole merge, it asks a {@link MergeChoicePrompt} to resolve <em>each</em> {@link Decision} on its own.
 * This is the seam an interactive merge UI implements — it puts a decision's conflicting local and
 * incoming operations in front of the user and lets them pick per conflict — so one merge can keep the
 * local side of one collision and take the incoming side of the next, which no single headless
 * {@link PreferLocalPolicy} / {@link PreferIncomingPolicy} can express.
 *
 * <p>A prompt returns {@code null} to abort the whole merge (raising {@link MergeAbortedException}, which
 * leaves the workspace untouched). Every decision presented is recorded in the order the merge raised it,
 * so a caller can review, log, or replay the session.
 */
public final class InteractiveMergePolicy implements HeadlessMergePolicy {

    /** Resolves one decision the way a user would at a merge UI, or {@code null} to abort the merge. */
    @FunctionalInterface
    public interface MergeChoicePrompt {
        MergeChoice choose(Decision decision);
    }

    private final MergeChoicePrompt prompt;
    private final List<Decision> presented = new ArrayList<>();

    public InteractiveMergePolicy(MergeChoicePrompt prompt) {
        this.prompt = prompt;
    }

    @Override
    public MergeChoice decide(Decision decision) {
        presented.add(decision);
        MergeChoice choice = prompt.choose(decision);
        if (choice == null) {
            throw new MergeAbortedException("merge aborted by the user at decision " + presented.size());
        }
        return choice;
    }

    /** The decisions put to the prompt, in the order the merge raised them. */
    public List<Decision> presented() {
        return List.copyOf(presented);
    }
}
