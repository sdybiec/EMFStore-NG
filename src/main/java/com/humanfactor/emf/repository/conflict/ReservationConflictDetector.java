package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.humanfactor.emf.repository.conflict.ReservationSet.RefKind.ADD;
import static com.humanfactor.emf.repository.conflict.ReservationSet.RefKind.REMOVE;

/**
 * A reservation-based conflict detector (spec §8; EMFStore's reservation-map approach): it finds conflicts by
 * intersecting operation <em>footprints</em> ({@link ReservationSet}) rather than the pairwise
 * {@link ConflictDetectionStrategy#conflicts} dispatch. It is a <b>drop-in</b> for
 * {@link ConflictDetector#detect} — for any inputs it produces the same {@link Conflict}/{@link Severity}
 * results as {@link FineGrainedConflictStrategy} under the same {@link FeatureConflictPolicy} — but the two
 * customizable rules are expressed as reservation <em>granularity</em>:
 *
 * <ul>
 *   <li><b>Order-relax</b> — an unordered feature's multi-valued claim drops its ordering (soft) collisions, so
 *       two edits that differ only in resulting order no longer intersect.</li>
 *   <li><b>Keyed uniqueness</b> — a set-level key claim: two sides adding different elements under the same key
 *       intersect on that key → hard.</li>
 * </ul>
 *
 * <p>Severity comes from resolving the <em>kind</em> of each intersection — the delete-vs-use, single-slot, and
 * reference-index (§8.5) tables re-expressed over footprints — which is why the verdicts match the pairwise
 * strategy exactly. {@link #detect} finds candidate pairs through the shared {@link ReservationIndex} (O(n)) and
 * grades them here; each op's footprint is compiled once and cached.
 *
 * <p>This class grades with footprints throughout. To keep the shipped hard/soft grading and merge decisions
 * while gaining the same candidate finder, use {@link ConflictDetector#reservationBacked} instead — it indexes
 * with {@link ReservationIndex} and grades with the pairwise strategy.
 */
public final class ReservationConflictDetector {

    private final FeatureConflictPolicy policy;
    // Each op's footprint is derived once and reused across every comparison it takes part in (keyed by identity;
    // the footprint depends only on the op and the fixed policy). Not thread-safe — one detector per detection.
    private final Map<AbstractOperation, Footprint> footprints = new IdentityHashMap<>();

    public ReservationConflictDetector() {
        this(FeatureConflictPolicy.defaults());
    }

    public ReservationConflictDetector(FeatureConflictPolicy policy) {
        this.policy = policy;
    }

    /**
     * All conflicts between the incoming and local operation sets — same shape and result as
     * {@link ConflictDetector#detect}, found through the {@link ReservationIndex}: each local op is graded only
     * against the incoming ops that share a reservation key, in incoming order, so the result list is identical
     * to the brute force one (see {@link #detectBruteForce}).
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
        return Severity.max(worst, keyedConflict(fl.keyedAdds(), fi.keyedAdds()));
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
        Footprint compiled = new Footprint(reservations, ReservationIndex.keyedAdditions(op, policy));
        footprints.put(op, compiled);
        return compiled;
    }

    /** An operation's derived footprint: its primitive reservations and its keyed additions. */
    private record Footprint(List<ReservationSet> primitives, List<ReservationIndex.KeyedAdd> keyedAdds) {}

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

    private static boolean isPair(ReservationSet.RefKind a, ReservationSet.RefKind b,
                                  ReservationSet.RefKind x, ReservationSet.RefKind y) {
        return (a == x && b == y) || (a == y && b == x);
    }
}
