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
import java.util.Optional;
import java.util.Set;

/**
 * An inverted index over operation reservation keys — the O(n) candidate finder shared by
 * {@link ReservationConflictDetector} and {@link ConflictDetector#reservationBacked}. Each incoming op is indexed
 * by the keys its footprint claims; a local op's candidates are the incoming ops that share at least one key.
 *
 * <p>The keying is a <b>sound over-approximation</b> (spec §8.2): every conflict source implies a shared key, so
 * two ops with disjoint key sets cannot conflict and are safely skipped — a delete-vs-use shares the element id;
 * a single-slot or multi-valued collision shares the owner element id (both list it in {@code uses}); a
 * shared-target multi collision shares the target id; a keyed-uniqueness collision shares the
 * {@code (feature, key)} partition. Coarser than necessary (it may make non-conflicting candidates), which only
 * costs an extra severity check — never a missed conflict.
 */
final class ReservationIndex {

    /** A keyed addition an operation performs: an element added under a key into a keyed feature. */
    record KeyedAdd(String feature, Object key, ModelElementId element) {}

    /** A keyed-uniqueness index key: two ops filling the same partition are candidates. */
    private record KeyPartition(String feature, Object key) {}

    private final Map<Object, List<AbstractOperation>> buckets = new HashMap<>();
    private final Map<AbstractOperation, Integer> position = new IdentityHashMap<>();
    private final FeatureConflictPolicy policy;

    ReservationIndex(List<AbstractOperation> incoming, FeatureConflictPolicy policy) {
        this.policy = policy;
        for (int idx = 0; idx < incoming.size(); idx++) {
            AbstractOperation op = incoming.get(idx);
            position.put(op, idx);
            for (Object key : keys(op, policy)) {
                buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(op);
            }
        }
    }

    /** The indexed incoming ops that share a reservation key with {@code local}, in incoming order. */
    List<AbstractOperation> candidatesFor(AbstractOperation local) {
        Set<AbstractOperation> candidates = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object key : keys(local, policy)) {
            List<AbstractOperation> bucket = buckets.get(key);
            if (bucket != null) {
                candidates.addAll(bucket);
            }
        }
        List<AbstractOperation> ordered = new ArrayList<>(candidates);
        ordered.sort(Comparator.comparingInt(position::get)); // restore incoming order for an identical result list
        return ordered;
    }

    // ---- shared footprint helpers (the single source of the keying logic) ------

    static List<AbstractOperation> flatten(AbstractOperation op) {
        return op instanceof CompositeOperation c ? c.subOperationsStar() : List.of(op);
    }

    /** The index keys an operation claims — its footprint elements plus any keyed partitions it fills. */
    static Set<Object> keys(AbstractOperation op, FeatureConflictPolicy policy) {
        List<ReservationSet> reservations = new ArrayList<>();
        for (AbstractOperation primitive : flatten(op)) {
            reservations.add(ReservationSet.of(primitive, policy));
        }
        return keysFrom(reservations, keyedAdditions(op, policy));
    }

    /** The index keys implied by already-derived footprints — used when the reservations are cached. */
    static Set<Object> keysFrom(List<ReservationSet> reservations, List<KeyedAdd> keyedAdds) {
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
        return keys;
    }

    /** The keyed additions an operation performs (the key read from the element's create in the same op). */
    static List<KeyedAdd> keyedAdditions(AbstractOperation op, FeatureConflictPolicy policy) {
        List<AbstractOperation> primitives = flatten(op);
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
}
