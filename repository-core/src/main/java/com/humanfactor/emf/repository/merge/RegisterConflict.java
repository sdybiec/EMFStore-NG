package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.util.List;
import java.util.Optional;

/**
 * A {@link Decision} that is exactly a <b>single-valued register collision</b>: each side is one
 * {@link AttributeOperation} writing a non-null value to the <em>same</em> feature of the <em>same</em> element. This is
 * the shape both {@link JoinMergePolicy} (Tier A, resolve by a value join) and {@link TimeBasedLwwPolicy} (Tier B,
 * resolve by commit time) can resolve exactly; anything else — a multi-operation cluster, mixed targets, or a clear
 * (a {@code null} write) — is not a register conflict and is left to the fallback policy.
 */
record RegisterConflict(String feature, ModelElementId elementId, Object localValue, Object incomingValue) {

    /** The register conflict a decision represents, or empty when it is not a clean 1:1 same-target register write. */
    static Optional<RegisterConflict> from(Decision decision) {
        Optional<AttributeOperation> local = soleAttributeWrite(decision.localOperations());
        Optional<AttributeOperation> incoming = soleAttributeWrite(decision.incomingOperations());
        if (local.isEmpty() || incoming.isEmpty()) {
            return Optional.empty(); // not a clean 1:1 register write on each side
        }
        AttributeOperation l = local.get();
        AttributeOperation i = incoming.get();
        if (!l.featureName().equals(i.featureName()) || !l.modelElementId().equals(i.modelElementId())) {
            return Optional.empty(); // different targets — not a single register decision
        }
        if (l.newValue() == null || i.newValue() == null) {
            return Optional.empty(); // a clear is not a register write — resolving needs two values
        }
        return Optional.of(new RegisterConflict(l.featureName(), l.modelElementId(), l.newValue(), i.newValue()));
    }

    /** The one attribute write in {@code ops} when that is all it is, else empty. */
    private static Optional<AttributeOperation> soleAttributeWrite(List<AbstractOperation> ops) {
        if (ops.size() != 1 || !(ops.get(0) instanceof AttributeOperation a)) {
            return Optional.empty();
        }
        return Optional.of(a);
    }
}
