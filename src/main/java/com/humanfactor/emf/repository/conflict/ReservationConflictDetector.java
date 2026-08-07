package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.humanfactor.emf.repository.conflict.ReservationSet.RefKind.ADD;
import static com.humanfactor.emf.repository.conflict.ReservationSet.RefKind.REMOVE;

/**
 * A reservation-based conflict detector (spec §8; EMFStore's reservation-map approach): it finds conflicts by
 * intersecting operation <em>footprints</em> ({@link ReservationSet}) rather than the pairwise
 * {@link ConflictDetectionStrategy#conflicts} dispatch. With its default (no opposite awareness) it is a
 * <b>drop-in</b> for {@link ConflictDetector#detect} — for any inputs it produces the same
 * {@link Conflict}/{@link Severity} results as {@link FineGrainedConflictStrategy} under the same
 * {@link FeatureConflictPolicy} — but the two customizable rules are expressed as reservation <em>granularity</em>:
 *
 * <ul>
 *   <li><b>Order-relax</b> — an unordered feature's multi-valued claim drops its ordering (soft) collisions;</li>
 *   <li><b>Keyed uniqueness</b> — a set-level key claim: two sides adding different elements under the same key
 *       intersect on that key → hard.</li>
 * </ul>
 *
 * <p><b>Opposite reservations</b> ({@link #withOpposites}, EMFStore's {@code OppositeReservationMap}) are an
 * <em>opt-in</em> extra dimension. A bidirectional reference operation implies an edit on the other end:
 * {@code A.ref = B} makes {@code B.oppositeRef} point at {@code A}. When {@code oppositeRef} is single-valued,
 * two operations that force the <em>same</em> {@code B.oppositeRef} to <em>different</em> owners contradict — even
 * though neither names the other's element, so the structural pass (and the pairwise strategy) miss it when the
 * opposite operation was not itself recorded (the API-recorder case; the notification recorder records both ends
 * and so is already covered). This catches strictly more than the pairwise strategy, so it is off by default —
 * enabling it is a deliberate, stronger check, not a drop-in. It needs each op's opposite feature
 * ({@code EReference.getEOpposite()}, stamped by the notification translator) and the set of single-valued
 * reference feature names ({@link com.humanfactor.emf.repository.emf.EmfModelMapper}).
 */
public final class ReservationConflictDetector {

    private final FeatureConflictPolicy policy;
    private final Set<String> singleValuedOpposites; // opposite features to treat as 1:1; empty ⇒ dimension off
    // Each op's footprint is derived once and reused across every comparison it takes part in (keyed by identity;
    // the footprint depends only on the op, the fixed policy, and the fixed opposite set). Not thread-safe.
    private final Map<AbstractOperation, Footprint> footprints = new IdentityHashMap<>();

    public ReservationConflictDetector() {
        this(FeatureConflictPolicy.defaults(), Set.of());
    }

    public ReservationConflictDetector(FeatureConflictPolicy policy) {
        this(policy, Set.of());
    }

    private ReservationConflictDetector(FeatureConflictPolicy policy, Set<String> singleValuedOpposites) {
        this.policy = policy;
        this.singleValuedOpposites = singleValuedOpposites;
    }

    /**
     * A detector that additionally reserves the opposite endpoint of bidirectional reference operations, treating
     * an opposite feature as 1:1 (a contradiction slot) when its name is in {@code singleValuedFeatures}. This
     * catches the cross-owner opposite contradiction the structural pass cannot; it is strictly stronger than the
     * pairwise strategy, so it is opt-in.
     */
    public ReservationConflictDetector withOpposites(Set<String> singleValuedFeatures) {
        return new ReservationConflictDetector(policy, Set.copyOf(singleValuedFeatures));
    }

    /**
     * All conflicts between the incoming and local operation sets — same shape as {@link ConflictDetector#detect},
     * found through the {@link ReservationIndex}: each local op is graded only against the incoming ops that share
     * a reservation key, in incoming order, so the result list is identical to the brute force one.
     */
    public ConflictResult detect(List<AbstractOperation> incoming, List<AbstractOperation> local) {
        ReservationIndex index = new ReservationIndex(incoming, policy);
        List<Conflict> conflicts = new ArrayList<>();
        for (AbstractOperation l : local) {
            for (AbstractOperation i : index.candidatesFor(l)) {
                Severity s = severity(l, i);
                if (s.isConflict()) {
                    conflicts.add(new Conflict(l, i, s));
                }
            }
        }
        return new ConflictResult(conflicts);
    }

    /** The reference brute-force path (every pair) — the oracle the inverted index is verified against. */
    ConflictResult detectBruteForce(List<AbstractOperation> incoming, List<AbstractOperation> local) {
        List<Conflict> conflicts = new ArrayList<>();
        for (AbstractOperation l : local) {
            for (AbstractOperation i : incoming) {
                Severity s = severity(l, i);
                if (s.isConflict()) {
                    conflicts.add(new Conflict(l, i, s));
                }
            }
        }
        return new ConflictResult(conflicts);
    }

    /** The severity at which two operations conflict, by footprint intersection (footprints derived once each). */
    public Severity severity(AbstractOperation local, AbstractOperation incoming) {
        Footprint fl = footprint(local);
        Footprint fi = footprint(incoming);
        Severity worst = Severity.NONE;
        for (ReservationSet a : fl.primitives()) {
            for (ReservationSet b : fi.primitives()) {
                worst = Severity.max(worst, primitiveConflict(a, b));
                if (worst == Severity.HARD) {
                    return Severity.HARD;
                }
            }
        }
        worst = Severity.max(worst, keyedConflict(fl.keyedAdds(), fi.keyedAdds()));
        return Severity.max(worst, oppositeConflict(fl.opposites(), fi.opposites()));
    }

    /** The compiled footprint of an operation, built once and cached (see {@link #footprints}). */
    private Footprint footprint(AbstractOperation op) {
        Footprint cached = footprints.get(op);
        if (cached != null) {
            return cached;
        }
        List<AbstractOperation> primitives = ReservationIndex.flatten(op);
        List<ReservationSet> reservations = new ArrayList<>(primitives.size());
        for (AbstractOperation primitive : primitives) {
            reservations.add(ReservationSet.of(primitive, policy));
        }
        Footprint compiled = new Footprint(
                reservations, ReservationIndex.keyedAdditions(op, policy), oppositeClaims(primitives));
        footprints.put(op, compiled);
        return compiled;
    }

    /** An operation's derived footprint: primitive reservations, keyed additions, and opposite-endpoint claims. */
    private record Footprint(List<ReservationSet> primitives, List<ReservationIndex.KeyedAdd> keyedAdds,
                             List<OppositeClaim> opposites) {}

    /** Intersect two primitive footprints: the worst of the delete-vs-use, single-slot, and index collisions. */
    private Severity primitiveConflict(ReservationSet a, ReservationSet b) {
        // Delete vs any op using that element (§8.4): the deletes/uses reservations overlap.
        if ((a.deletes != null && b.uses.contains(a.deletes))
                || (b.deletes != null && a.uses.contains(b.deletes))) {
            return Severity.HARD;
        }
        // Single-valued slot (§8.4): same element+feature+op type, different value.
        if (a.single != null && b.single != null
                && a.single.element().equals(b.single.element())
                && a.single.feature().equals(b.single.feature())
                && a.single.opType() == b.single.opType()
                && !Objects.equals(a.single.newValue(), b.single.newValue())) {
            return Severity.HARD;
        }
        // Multi-valued reference (§8.5): the reference-index tables over the two claims.
        if (a.multi != null && b.multi != null
                && a.multi.element().equals(b.multi.element())
                && a.multi.feature().equals(b.multi.feature())) {
            return indexSeverity(a.multi, b.multi);
        }
        return Severity.NONE;
    }

    /** The §8.5 reference-index tables, resolved from the two claims' shared targets, kinds, and orderedness. */
    private Severity indexSeverity(ReservationSet.MultiClaim a, ReservationSet.MultiClaim b) {
        boolean sharesTarget = !Collections.disjoint(a.targets(), b.targets());
        Severity structural;
        if (sharesTarget) {
            // Table 1 — same referenced element on both sides.
            if (isPair(a.kind(), b.kind(), ADD, REMOVE)) {
                structural = Severity.HARD;                             // presence conflict
            } else if (a.kind() != REMOVE && b.kind() != REMOVE) {
                structural = Severity.SOFT;                            // add/add, add/move, move/move → index
            } else {
                structural = Severity.NONE;                           // remove/remove, remove/move
            }
        } else {
            // Table 2 — different referenced elements: only remove/remove is order-independent.
            structural = (a.kind() == REMOVE && b.kind() == REMOVE) ? Severity.NONE : Severity.SOFT;
        }
        // Order-relax: for an unordered feature an ordering-only (soft) collision is no collision at all.
        if (structural == Severity.SOFT && !a.ordered()) {
            return Severity.NONE;
        }
        return structural;
    }

    /** Set-level keyed-uniqueness collision: two sides add different elements sharing a key into a keyed feature. */
    private static Severity keyedConflict(List<ReservationIndex.KeyedAdd> localAdds,
                                          List<ReservationIndex.KeyedAdd> incomingAdds) {
        if (localAdds.isEmpty() || incomingAdds.isEmpty()) {
            return Severity.NONE;
        }
        for (ReservationIndex.KeyedAdd la : localAdds) {
            for (ReservationIndex.KeyedAdd ia : incomingAdds) {
                if (la.feature().equals(ia.feature())
                        && Objects.equals(la.key(), ia.key())
                        && !la.element().equals(ia.element())) {
                    return Severity.HARD;
                }
            }
        }
        return Severity.NONE;
    }

    // ---- opposite reservations (opt-in) ----------------------------------------

    /** What a bidirectional reference op implies for a single-valued opposite endpoint {@code (target, feature)}. */
    private record OppositeClaim(ModelElementId target, String feature, ModelElementId owner) {}

    /**
     * A hard conflict when two ops force the same single-valued opposite endpoint to different owners — e.g.
     * {@code A.ref = B} (so {@code B.opp = A}) versus {@code C.ref = B} (so {@code B.opp = C}). A {@code null}
     * owner is a detach (a remove/unset); attach-vs-detach on the same endpoint contradicts too.
     */
    private static Severity oppositeConflict(List<OppositeClaim> local, List<OppositeClaim> incoming) {
        if (local.isEmpty() || incoming.isEmpty()) {
            return Severity.NONE;
        }
        for (OppositeClaim l : local) {
            for (OppositeClaim i : incoming) {
                if (l.target().equals(i.target()) && l.feature().equals(i.feature())
                        && !Objects.equals(l.owner(), i.owner())) {
                    return Severity.HARD;
                }
            }
        }
        return Severity.NONE;
    }

    /** The opposite-endpoint claims of an op's primitives — empty unless the opposite dimension is enabled. */
    private List<OppositeClaim> oppositeClaims(List<AbstractOperation> primitives) {
        if (singleValuedOpposites.isEmpty()) {
            return List.of();
        }
        List<OppositeClaim> claims = new ArrayList<>();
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
                    claims.add(new OppositeClaim(s.newValue(), opposite, owner));   // new.opp = owner
                }
                if (s.oldValue() != null) {
                    claims.add(new OppositeClaim(s.oldValue(), opposite, null));     // old.opp detached
                }
            } else if (p instanceof MultiReferenceOperation m) {
                ModelElementId claimed = m.isAdd() ? owner : null; // add attaches to owner; remove detaches
                for (ModelElementId value : m.values()) {
                    claims.add(new OppositeClaim(value, opposite, claimed));
                }
            }
        }
        return claims;
    }

    private static boolean isPair(ReservationSet.RefKind a, ReservationSet.RefKind b,
                                  ReservationSet.RefKind x, ReservationSet.RefKind y) {
        return (a == x && b == y) || (a == y && b == x);
    }
}
