package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The opposite-endpoint reservation of a bidirectional reference edit (EMFStore's {@code OppositeReservationMap}),
 * shared by both grading paths so they cannot diverge: the pairwise {@link FineGrainedConflictStrategy} overlay
 * and the footprint {@link ReservationConflictDetector} dimension.
 *
 * <p>{@code A.ref = B} implies {@code B.oppositeRef = A}. When {@code oppositeRef} is single-valued, two
 * operations that force the same {@code B.oppositeRef} to different owners contradict — a conflict neither op
 * names (see the reservation design note). This is only computed for the reference feature names a caller
 * declares single-valued; with an empty set it is inert, so it is opt-in and never fires by default.
 */
final class OppositeReservations {

    private OppositeReservations() {
    }

    /** What a bidirectional reference op implies for a single-valued opposite endpoint {@code (target, feature)}. */
    record Claim(ModelElementId target, String feature, ModelElementId owner) {}

    /**
     * The opposite-endpoint claims of an operation's primitives; empty unless the opposite dimension is enabled.
     *
     * <h2>A reparent contributes nothing here, and that is correct rather than an oversight</h2>
     * Written down because it looks exactly like the defect class this branch has hit seven times — a reader
     * that dispatches on operation type and was never taught about a new one. It is not, and the difference is
     * worth being able to check rather than re-derive.
     *
     * <p>This filter needs {@code bidirectional()} and {@code oppositeFeature()}, which live on
     * {@link ReferenceOperation}. {@code ReparentOperation} is a {@code FeatureOperation} and carries neither:
     * it names two containment features but no opposite for either, so there is no claim it could make that
     * would not be invented. Containment's own "opposite" — a child's single container — is a separate
     * dimension with its own contributor ({@code ReservationContributors.containers}), which a reparent
     * <em>does</em> now contribute to.
     *
     * <p>So the rule for anyone auditing this file: a reparent skipped here is by construction; a reparent
     * missing from {@code containers} or {@code slots} would be the defect.
     */
    static List<Claim> claims(List<AbstractOperation> primitives, Set<String> singleValuedOpposites) {
        if (singleValuedOpposites.isEmpty()) {
            return List.of();
        }
        List<Claim> claims = new ArrayList<>();
        for (AbstractOperation p : primitives) {
            if (!(p instanceof ReferenceOperation ref) || !ref.bidirectional()
                    || p instanceof MReferenceMoveOperation) { // a move leaves the opposite endpoint unchanged
                continue;
            }
            String opposite = ref.oppositeFeature();
            if (opposite == null || !singleValuedOpposites.contains(opposite)) {
                continue;
            }
            ModelElementId owner = ref.modelElementId();
            if (p instanceof SingleReferenceOperation s) {
                if (s.newValue() != null) {
                    claims.add(new Claim(s.newValue(), opposite, owner));   // new.opp = owner
                }
                if (s.oldValue() != null) {
                    claims.add(new Claim(s.oldValue(), opposite, null));     // old.opp detached
                }
            } else if (p instanceof MultiReferenceOperation m) {
                ModelElementId claimed = m.isAdd() ? owner : null; // add attaches to owner; remove detaches
                for (ModelElementId value : m.values()) {
                    claims.add(new Claim(value, opposite, claimed));
                }
            }
        }
        return claims;
    }

    /**
     * A hard conflict when two ops force the same single-valued opposite endpoint to different owners — e.g.
     * {@code A.ref = B} (so {@code B.opp = A}) versus {@code C.ref = B} (so {@code B.opp = C}); a {@code null}
     * owner is a detach, so attach-vs-detach on the same endpoint contradicts too.
     */
    static Severity conflict(List<Claim> local, List<Claim> incoming) {
        if (local.isEmpty() || incoming.isEmpty()) {
            return Severity.NONE;
        }
        for (Claim l : local) {
            for (Claim i : incoming) {
                if (l.target().equals(i.target()) && l.feature().equals(i.feature())
                        && !Objects.equals(l.owner(), i.owner())) {
                    return Severity.HARD;
                }
            }
        }
        return Severity.NONE;
    }

    /** The opposite conflict between two whole operations (composites flattened). Inert when the set is empty. */
    static Severity conflict(AbstractOperation a, AbstractOperation b, Set<String> singleValuedOpposites) {
        if (singleValuedOpposites.isEmpty()) {
            return Severity.NONE;
        }
        List<Claim> local = claims(ReservationIndex.flatten(a), singleValuedOpposites);
        if (local.isEmpty()) {
            return Severity.NONE;
        }
        return conflict(local, claims(ReservationIndex.flatten(b), singleValuedOpposites));
    }
}
