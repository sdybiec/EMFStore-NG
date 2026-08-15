package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves conflicts on join-merged features (ADR 0009 Tier A) by a {@link JoinSemilattice}, so their concurrent writes
 * converge deterministically with no user prompt; delegates every other decision to a {@code fallback} policy
 * (an interactive UI, {@link AbortOnHardConflictPolicy}, …). It changes only <em>which side is kept</em> — never the
 * {@link Merger} — so it composes with the existing two-phase merge untouched.
 *
 * <p>It takes over a decision only when it can resolve it <b>exactly</b>: a single-valued register on one joinable
 * feature whose join {@linkplain JoinSemilattice#selectsaSide selects a side}. Anything else — a multi-operation
 * decision, a mixed-feature cluster, a null operand, a value-synthesizing join whose result is a third value, or a join
 * that <em>throws</em> on the two values (a mis-declared join over incomparable/mismatched types) — is delegated, not
 * silently mis-resolved and never allowed to abort the merge. See {@code docs/design/join-merge-policy-seam.md}.
 */
public final class JoinMergePolicy implements HeadlessMergePolicy {

    private final FeatureJoins joins;
    private final HeadlessMergePolicy fallback;

    public JoinMergePolicy(FeatureJoins joins, HeadlessMergePolicy fallback) {
        this.joins = Objects.requireNonNull(joins, "joins");
        this.fallback = Objects.requireNonNull(fallback, "fallback");
    }

    @Override
    public MergeChoice decide(Decision decision) {
        return registerChoice(decision).orElseGet(() -> fallback.decide(decision));
    }

    /** A side-choice when the decision is one joinable single-valued register whose join selects a side; else empty. */
    private Optional<MergeChoice> registerChoice(Decision decision) {
        Optional<AttributeOperation> local = soleAttributeWrite(decision.localOperations());
        Optional<AttributeOperation> incoming = soleAttributeWrite(decision.incomingOperations());
        if (local.isEmpty() || incoming.isEmpty()) {
            return Optional.empty(); // not a clean 1:1 register write — leave it to the fallback
        }
        AttributeOperation l = local.get();
        AttributeOperation i = incoming.get();
        if (!l.featureName().equals(i.featureName()) || !l.modelElementId().equals(i.modelElementId())) {
            return Optional.empty(); // different targets — not a single register decision
        }
        Object lv = l.newValue();
        Object iv = i.newValue();
        if (lv == null || iv == null) {
            return Optional.empty(); // a join needs two values — a clear is not a register write
        }
        return joins.joinFor(l.featureName()).flatMap(join -> {
            Object merged;
            try {
                merged = join.join(lv, iv);
            } catch (RuntimeException joinFailed) {
                // A mis-declared join over incompatible values (e.g. a max over incomparable types → ClassCastException).
                // Never let it abort the merge: fall through to the policy/wizard, which resolves the collision safely.
                return Optional.empty();
            }
            if (iv.equals(merged)) {
                return Optional.of(MergeChoice.ACCEPT_INCOMING);
            }
            if (lv.equals(merged)) {
                return Optional.of(MergeChoice.ACCEPT_LOCAL);
            }
            return Optional.empty(); // join is a third value (a value-synthesizing CRDT) — out of Tier-A reach; delegate
        });
    }

    /** The one attribute write in {@code ops} when that is all it is, else empty (a register decision is 1:1). */
    private static Optional<AttributeOperation> soleAttributeWrite(List<AbstractOperation> ops) {
        if (ops.size() != 1 || !(ops.get(0) instanceof AttributeOperation a)) {
            return Optional.empty();
        }
        return Optional.of(a);
    }
}
