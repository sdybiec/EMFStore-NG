package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.HashSet;
import java.util.Set;

/**
 * The model state one <em>primitive</em> operation lays claim to — its footprint (spec §8.3, EMFStore's
 * reservation-map idea). {@link ReservationConflictDetector} builds these and finds conflicts by intersecting
 * two footprints, instead of the pairwise {@code conflicts(a, b)} dispatch. The two customizable rules live
 * entirely in <em>what gets reserved</em>:
 *
 * <ul>
 *   <li><b>Order-relax</b> — a multi-valued claim records whether its feature is <em>ordered</em>
 *       ({@link FeatureConflictPolicy#isOrdered}); an unordered claim's ordering (soft) collisions are dropped,
 *       so only presence collisions (add vs remove of the same element) survive.</li>
 *   <li><b>Keyed uniqueness</b> — is a set-level claim ({@link ReservationConflictDetector} reads it from the
 *       created element's key), so it is not carried here on a single primitive.</li>
 * </ul>
 *
 * <p>A footprint has four dimensions, mirroring the operation taxonomy: an element it <b>deletes</b>, the
 * elements it <b>uses</b> (touches or references — the delete-vs-use collision), a <b>single-valued</b> claim
 * (one attribute/reference slot), and a <b>multi-valued</b> claim (targets + kind + orderedness). A composite
 * has none of its own; the detector flattens it to primitives.
 */
public final class ReservationSet {

    /** How a multi-valued operation touches a referenced element. */
    public enum RefKind { ADD, REMOVE, MOVE }

    /** A single-valued slot claim: same {@code (element, feature)} and op type with a different value conflicts. */
    public record SingleClaim(ModelElementId element, String feature, Class<?> opType, Object newValue) {}

    /** A multi-valued claim: the targets touched, the kind, and whether the feature's order is significant. */
    public record MultiClaim(ModelElementId element, String feature, RefKind kind,
                             Set<ModelElementId> targets, boolean ordered) {}

    final ModelElementId deletes;        // the element this op deletes, or null
    final Set<ModelElementId> uses;      // elements this op touches or names (its "refers-to" set)
    final SingleClaim single;            // an attribute/single-reference slot, or null
    final MultiClaim multi;              // a multi-valued reference edit, or null

    private ReservationSet(ModelElementId deletes, Set<ModelElementId> uses, SingleClaim single, MultiClaim multi) {
        this.deletes = deletes;
        this.uses = uses;
        this.single = single;
        this.multi = multi;
    }

    /** The footprint of one primitive operation under {@code policy} (composites carry no direct claim). */
    public static ReservationSet of(AbstractOperation op, FeatureConflictPolicy policy) {
        Set<ModelElementId> uses = uses(op);
        if (op instanceof CreateDeleteOperation cd) {
            return new ReservationSet(cd.isDelete() ? cd.modelElementId() : null, uses, null, null);
        }
        if (op instanceof AttributeOperation a) {
            return new ReservationSet(null, uses,
                    new SingleClaim(a.modelElementId(), a.featureName(), AttributeOperation.class, a.newValue()), null);
        }
        if (op instanceof SingleReferenceOperation s) {
            return new ReservationSet(null, uses,
                    new SingleClaim(s.modelElementId(), s.featureName(), SingleReferenceOperation.class, s.newValue()),
                    null);
        }
        if (op instanceof MReferenceMoveOperation mv) {
            return new ReservationSet(null, uses, null, new MultiClaim(mv.modelElementId(), mv.featureName(),
                    RefKind.MOVE, Set.of(mv.value()), policy.isOrdered(mv.featureName())));
        }
        if (op instanceof MultiReferenceOperation m) {
            return new ReservationSet(null, uses, null, new MultiClaim(m.modelElementId(), m.featureName(),
                    m.isAdd() ? RefKind.ADD : RefKind.REMOVE, Set.copyOf(m.values()), policy.isOrdered(m.featureName())));
        }
        return new ReservationSet(null, uses, null, null);
    }

    /** The elements {@code op} touches or names — its own element (if a feature op) plus any referenced ids. */
    private static Set<ModelElementId> uses(AbstractOperation op) {
        Set<ModelElementId> ids = new HashSet<>();
        if (op instanceof FeatureOperation fo) {
            ids.add(fo.modelElementId());
        }
        if (op instanceof MReferenceMoveOperation mv) {
            ids.add(mv.value());
        } else if (op instanceof MultiReferenceOperation m) {
            ids.addAll(m.values());
        } else if (op instanceof SingleReferenceOperation s) {
            if (s.oldValue() != null) {
                ids.add(s.oldValue());
            }
            if (s.newValue() != null) {
                ids.add(s.newValue());
            }
        }
        return ids;
    }
}
