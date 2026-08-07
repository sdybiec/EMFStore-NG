package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static com.humanfactor.emf.repository.conflict.ReservationSet.RefKind.ADD;
import static com.humanfactor.emf.repository.conflict.ReservationSet.RefKind.MOVE;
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
 * strategy exactly. Composites are flattened to primitives (as the strategy recurses), so a top-level
 * conflict's severity is the worst over the primitive footprints, plus the set-level keyed overlay.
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
     * {@link ConflictDetector#detect}, but found through an <b>inverted index</b> over reservation keys instead
     * of the O(local × incoming) double loop. Each incoming op is indexed by the keys its footprint claims
     * (the elements it deletes/uses, and any keyed-partition it fills); each local op then resolves only against
     * the incoming ops that share at least one key — its <em>candidates</em>. Non-candidate pairs have disjoint
     * footprints and are provably {@link Severity#NONE} (see {@link #keys}), so skipping them yields the same
     * conflicts: only the number of {@link #severity} calls drops, from every pair to the overlapping ones.
     * Candidates are visited in incoming order, so the resulting list is identical to the brute-force one, not
     * just an equal set.
     */
    public ConflictResult detect(List<AbstractOperation> incoming, List<AbstractOperation> local) {
        Map<Object, List<AbstractOperation>> index = new HashMap<>();
        Map<AbstractOperation, Integer> position = new IdentityHashMap<>();
        for (int idx = 0; idx < incoming.size(); idx++) {
            AbstractOperation i = incoming.get(idx);
            position.put(i, idx);
            for (Object key : footprint(i).keys()) {
                index.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
            }
        }

        List<Conflict> conflicts = new ArrayList<>();
        for (AbstractOperation l : local) {
            Set<AbstractOperation> candidates = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Object key : footprint(l).keys()) {
                List<AbstractOperation> bucket = index.get(key);
                if (bucket != null) {
                    candidates.addAll(bucket);
                }
            }
            List<AbstractOperation> ordered = new ArrayList<>(candidates);
            ordered.sort(Comparator.comparingInt(position::get)); // restore incoming order for an identical list
            for (AbstractOperation i : ordered) {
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
        Footprint compiled = compile(op);
        footprints.put(op, compiled);
        return compiled;
    }

    /**
     * Derives an operation's footprint: the per-primitive {@link ReservationSet}s, its keyed additions, and the
     * index {@link Footprint#keys keys}. The keys are the sound over-approximation the inverted index turns on —
     * every conflict source implies a shared key, so two ops with disjoint key sets cannot conflict: a
     * delete-vs-use shares the element id; a single-slot or multi-valued collision shares the owner element id
     * (both list it in {@code uses}); a shared-target multi collision shares the target id; and a
     * keyed-uniqueness collision shares the {@code (feature, key)} partition. Coarser than necessary (it may make
     * non-conflicting candidates), which only costs an extra {@link #severity} call — never a missed conflict.
     */
    private Footprint compile(AbstractOperation op) {
        List<AbstractOperation> primitives = flatten(op);
        List<ReservationSet> reservations = new ArrayList<>(primitives.size());
        for (AbstractOperation primitive : primitives) {
            reservations.add(ReservationSet.of(primitive, policy));
        }
        List<KeyedAdd> keyedAdds = keyedAdditions(primitives);

        Set<Object> keys = new HashSet<>();
        for (ReservationSet r : reservations) {
            if (r.deletes != null) {
                keys.add(r.deletes);
            }
            keys.addAll(r.uses);
        }
        for (KeyedAdd keyed : keyedAdds) {
            keys.add(new KeyPartition(keyed.feature(), keyed.key()));
        }
        return new Footprint(reservations, keyedAdds, keys);
    }

    /** An operation's derived footprint: its primitive reservations, keyed additions, and index keys. */
    private record Footprint(List<ReservationSet> primitives, List<KeyedAdd> keyedAdds, Set<Object> keys) {}

    /** A keyed-uniqueness index key: two ops filling the same key partition are candidates. */
    private record KeyPartition(String feature, Object key) {}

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
                structural = Severity.HARD;                              // presence conflict
            } else if (a.kind() != REMOVE && b.kind() != REMOVE) {
                structural = Severity.SOFT;                             // add/add, add/move, move/move → index
            } else {
                structural = Severity.NONE;                            // remove/remove, remove/move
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
    private static Severity keyedConflict(List<KeyedAdd> localAdds, List<KeyedAdd> incomingAdds) {
        if (localAdds.isEmpty() || incomingAdds.isEmpty()) {
            return Severity.NONE;
        }
        for (KeyedAdd la : localAdds) {
            for (KeyedAdd ia : incomingAdds) {
                if (la.feature().equals(ia.feature())
                        && Objects.equals(la.key(), ia.key())
                        && !la.element().equals(ia.element())) {
                    return Severity.HARD;
                }
            }
        }
        return Severity.NONE;
    }

    private List<KeyedAdd> keyedAdditions(List<AbstractOperation> primitives) {
        Map<ModelElementId, ModelElement> createdHere = new HashMap<>();
        for (AbstractOperation p : primitives) {
            if (p instanceof CreateDeleteOperation cd && !cd.isDelete()) {
                for (ModelElement e : cd.elements()) {
                    createdHere.put(e.id(), e);
                }
            }
        }
        List<KeyedAdd> adds = new ArrayList<>();
        for (AbstractOperation p : primitives) {
            if (!(p instanceof MultiReferenceOperation m) || !m.isAdd() || p instanceof MReferenceMoveOperation) {
                continue;
            }
            Optional<String> keyAttribute = policy.uniqueKey(m.featureName());
            if (keyAttribute.isEmpty()) {
                continue;
            }
            for (ModelElementId value : m.values()) {
                ModelElement created = createdHere.get(value);
                if (created != null) {
                    adds.add(new KeyedAdd(m.featureName(), created.getAttribute(keyAttribute.get()), value));
                }
            }
        }
        return adds;
    }

    private static List<AbstractOperation> flatten(AbstractOperation op) {
        return op instanceof CompositeOperation c ? c.subOperationsStar() : List.of(op);
    }

    private static boolean isPair(ReservationSet.RefKind a, ReservationSet.RefKind b,
                                  ReservationSet.RefKind x, ReservationSet.RefKind y) {
        return (a == x && b == y) || (a == y && b == x);
    }

    private record KeyedAdd(String feature, Object key, ModelElementId element) {}
}
