package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;
import java.util.Objects;

/**
 * How a {@link HeadlessMergePolicy} resolves one {@link Decision} — richer than the binary {@link MergeChoice} so a
 * <b>value-synthesizing</b> policy (ADR 0009 <b>Tier C</b>: OR-set, PN-counter, RGA) can keep a <em>third</em> value,
 * neither side's. A plain {@link #of(MergeChoice) choice} keeps one side; {@link #synthesize(List) synthesis} rejects
 * the local side and applies its own operations on top of the incoming base, so the merged feature ends at the CRDT
 * join of the two values (which a binary accept-local/accept-incoming cannot express).
 *
 * <p>Every existing policy resolves via {@link HeadlessMergePolicy#decide}, wrapped into a choice-only resolution by
 * the seam's default {@link HeadlessMergePolicy#resolve}, so synthesis is purely additive.
 */
public record MergeResolution(MergeChoice choice, List<AbstractOperation> synthesizedOperations) {

    public MergeResolution {
        Objects.requireNonNull(choice, "choice");
        synthesizedOperations = List.copyOf(synthesizedOperations);
    }

    /** Keep one side, synthesizing nothing — the binary resolution every existing policy expresses. */
    public static MergeResolution of(MergeChoice choice) {
        return new MergeResolution(choice, List.of());
    }

    /**
     * Reject the local side and apply {@code synthesized} on top of the incoming base — a Tier-C resolution whose
     * operations transition the incoming value to the CRDT join. The synthesized operations also join the new pending
     * list (they are the local delta over the incoming base going forward).
     */
    public static MergeResolution synthesize(List<AbstractOperation> synthesized) {
        if (synthesized.isEmpty()) {
            throw new IllegalArgumentException("a synthesizing resolution needs at least one operation");
        }
        return new MergeResolution(MergeChoice.ACCEPT_INCOMING, synthesized);
    }

    /** Whether this resolution applies synthesized operations on top of the incoming base. */
    public boolean isSynthesized() {
        return !synthesizedOperations.isEmpty();
    }
}
