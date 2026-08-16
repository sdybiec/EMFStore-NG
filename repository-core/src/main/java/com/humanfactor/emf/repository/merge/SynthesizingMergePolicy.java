package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves conflicts on value-synthesizing join features (ADR 0009 <b>Tier C</b>) by <b>merging</b> the two values into
 * a third — an OR-set union, a PN-counter sum, an RGA sequence merge — rather than keeping a side. It claims a register
 * decision only when the declared {@link JoinSemilattice} yields a value that is <em>neither</em> operand; a join that
 * selects a side is Tier A's job ({@link JoinMergePolicy}) and is delegated, as is everything that is not a joinable
 * single-valued register.
 *
 * <p>Where Tier A can only pick local or incoming, Tier C emits a {@link MergeResolution#synthesize synthesizing
 * resolution}: it rejects the local side and contributes an {@link AttributeOperation} that moves the incoming value to
 * the join, so — after the {@link Merger} applies the incoming base — the feature ends at the CRDT merge, and that
 * operation joins the new pending list. This is why Tier C needed the richer resolution; the binary
 * accept-local/accept-incoming {@link MergeChoice} cannot express a third value.
 *
 * <p>Composes with Tier A over the <em>same</em> {@link FeatureJoins}:
 * {@code new JoinMergePolicy(joins, new SynthesizingMergePolicy(joins, fallback))} — a select-a-side join is resolved
 * by Tier A, a synthesizing one falls through to Tier C. As in Tier A, a mis-declared join that <em>throws</em> is
 * reported to a {@link JoinMergePolicy.MisfireListener} and then delegated, never allowed to abort the merge.
 */
public final class SynthesizingMergePolicy implements HeadlessMergePolicy {

    private final FeatureJoins joins;
    private final HeadlessMergePolicy fallback;
    private final JoinMergePolicy.MisfireListener onMisfire;

    public SynthesizingMergePolicy(FeatureJoins joins, HeadlessMergePolicy fallback) {
        this(joins, fallback, JoinMergePolicy.MisfireListener.NONE);
    }

    /** As {@link #SynthesizingMergePolicy(FeatureJoins, HeadlessMergePolicy)}, reporting a mis-declared join to {@code onMisfire}. */
    public SynthesizingMergePolicy(FeatureJoins joins, HeadlessMergePolicy fallback,
                                   JoinMergePolicy.MisfireListener onMisfire) {
        this.joins = Objects.requireNonNull(joins, "joins");
        this.fallback = Objects.requireNonNull(fallback, "fallback");
        this.onMisfire = Objects.requireNonNull(onMisfire, "onMisfire");
    }

    @Override
    public MergeChoice decide(Decision decision) {
        return resolve(decision).choice(); // the binary view: a synthesizing resolution reads as ACCEPT_INCOMING
    }

    @Override
    public MergeResolution resolve(Decision decision) {
        return synthesizedResolution(decision).orElseGet(() -> fallback.resolve(decision));
    }

    /** A synthesizing resolution when the join yields a third value; empty (delegate) for a side-selecting join or a throw. */
    private Optional<MergeResolution> synthesizedResolution(Decision decision) {
        return RegisterConflict.from(decision).flatMap(register ->
                joins.joinFor(register.feature()).flatMap(join -> synthesize(register, join)));
    }

    private Optional<MergeResolution> synthesize(RegisterConflict register, JoinSemilattice<Object> join) {
        Object merged;
        try {
            merged = join.join(register.localValue(), register.incomingValue());
        } catch (RuntimeException joinFailed) {
            onMisfire.onMisfire(register.feature(), register.localValue(), register.incomingValue(), joinFailed);
            return Optional.empty(); // a mis-declared join — surface it, then delegate (never abort)
        }
        if (register.localValue().equals(merged) || register.incomingValue().equals(merged)) {
            return Optional.empty(); // selects a side — Tier A's job (or the fallback's), not synthesis
        }
        // A third value: contribute an operation moving the incoming value to the join, on top of the incoming base.
        AbstractOperation synthesized =
                new AttributeOperation(register.elementId(), register.feature(), register.incomingValue(), merged);
        return Optional.of(MergeResolution.synthesize(List.of(synthesized)));
    }
}
