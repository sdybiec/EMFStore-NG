package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The default, fine-grained conflict-detection strategy (spec §8.4, §8.5). Detects
 * conflicts at the attribute and reference level of model elements, with hard/soft
 * severity per the reference-index tables of §8.5.
 */
public final class FineGrainedConflictStrategy implements ConflictDetectionStrategy {

    private enum Kind { ADD, REMOVE, MOVE }

    @Override
    public Severity conflicts(AbstractOperation a, AbstractOperation b) {
        // Composition (§8.4): a composite conflicts if any contained op does.
        if (a instanceof CompositeOperation c) {
            return maxConflict(c.subOperationsStar(), b, true);
        }
        if (b instanceof CompositeOperation c) {
            return maxConflict(c.subOperationsStar(), a, false);
        }

        // Delete vs any op referring to that element → hard (§8.4).
        if (isDelete(a) && refersTo(b, a.modelElementId())) {
            return Severity.HARD;
        }
        if (isDelete(b) && refersTo(a, b.modelElementId())) {
            return Severity.HARD;
        }

        if (!(a instanceof FeatureOperation fa) || !(b instanceof FeatureOperation fb)) {
            return Severity.NONE;
        }
        if (!fa.modelElementId().equals(fb.modelElementId())
                || !fa.featureName().equals(fb.featureName())) {
            return Severity.NONE;
        }

        // Same element + feature.
        if (isSingleValued(a) && isSingleValued(b)) {
            if (a.getClass() != b.getClass()) {
                return Severity.NONE; // incompatible ops on one feature — should not occur
            }
            return Objects.equals(singleNewValue(a), singleNewValue(b)) ? Severity.NONE : Severity.HARD;
        }
        if (a instanceof MultiReferenceOperation && b instanceof MultiReferenceOperation) {
            return referenceIndexSeverity((MultiReferenceOperation) a, (MultiReferenceOperation) b);
        }
        return Severity.NONE;
    }

    @Override
    public boolean requires(AbstractOperation a, AbstractOperation b) {
        if (a instanceof CompositeOperation c) {
            return c.subOperationsStar().stream().anyMatch(sub -> requires(sub, b));
        }
        if (b instanceof CompositeOperation c) {
            return c.subOperationsStar().stream().anyMatch(sub -> requires(a, sub));
        }
        // Create requirement (§8.4): any op referring to an element requires its create.
        if (b instanceof CreateDeleteOperation cd && !cd.isDelete()
                && refersTo(a, cd.modelElementId())) {
            return true;
        }
        // remove(x) requires a prior add(x) with overlapping values (§8.4).
        if (isPlainMulti(a) && !((MultiReferenceOperation) a).isAdd()
                && isPlainMulti(b) && ((MultiReferenceOperation) b).isAdd()
                && intersects(((MultiReferenceOperation) a).values(),
                              ((MultiReferenceOperation) b).values())) {
            return true;
        }
        return false;
    }

    // ---- reference-index severity tables (spec §8.5) --------------------------

    private Severity referenceIndexSeverity(MultiReferenceOperation a, MultiReferenceOperation b) {
        Kind ka = kind(a);
        Kind kb = kind(b);
        boolean sameX = intersects(values(a), values(b));
        if (sameX) {
            // Table 1 — same referenced element on both sides.
            if (ka == Kind.ADD && kb == Kind.ADD) return Severity.SOFT;   // index conflict
            if (isPair(ka, kb, Kind.ADD, Kind.REMOVE)) return Severity.HARD;
            if (isPair(ka, kb, Kind.ADD, Kind.MOVE)) return Severity.SOFT;
            if (ka == Kind.REMOVE && kb == Kind.REMOVE) return Severity.NONE;
            if (isPair(ka, kb, Kind.REMOVE, Kind.MOVE)) return Severity.NONE;
            if (ka == Kind.MOVE && kb == Kind.MOVE) return Severity.SOFT;
            return Severity.NONE;
        }
        // Table 2 — different referenced elements: only remove/remove is order-independent.
        if (ka == Kind.REMOVE && kb == Kind.REMOVE) {
            return Severity.NONE;
        }
        return Severity.SOFT;
    }

    private static boolean isPair(Kind ka, Kind kb, Kind x, Kind y) {
        return (ka == x && kb == y) || (ka == y && kb == x);
    }

    private static Kind kind(MultiReferenceOperation op) {
        if (op instanceof MReferenceMoveOperation) {
            return Kind.MOVE;
        }
        return op.isAdd() ? Kind.ADD : Kind.REMOVE;
    }

    private static Set<ModelElementId> values(MultiReferenceOperation op) {
        if (op instanceof MReferenceMoveOperation mv) {
            return Set.of(mv.value());
        }
        return new HashSet<>(op.values());
    }

    // ---- helpers ---------------------------------------------------------------

    private Severity maxConflict(List<AbstractOperation> subs, AbstractOperation other, boolean subsAreLeft) {
        Severity worst = Severity.NONE;
        for (AbstractOperation sub : subs) {
            Severity s = subsAreLeft ? conflicts(sub, other) : conflicts(other, sub);
            worst = Severity.max(worst, s);
            if (worst == Severity.HARD) {
                return worst;
            }
        }
        return worst;
    }

    private static boolean isDelete(AbstractOperation op) {
        return op instanceof CreateDeleteOperation cd && cd.isDelete();
    }

    private static boolean isSingleValued(AbstractOperation op) {
        return op instanceof AttributeOperation || op instanceof SingleReferenceOperation;
    }

    private static boolean isPlainMulti(AbstractOperation op) {
        return op instanceof MultiReferenceOperation && !(op instanceof MReferenceMoveOperation);
    }

    private static Object singleNewValue(AbstractOperation op) {
        if (op instanceof AttributeOperation a) {
            return a.newValue();
        }
        return ((SingleReferenceOperation) op).newValue();
    }

    /** Whether {@code op} refers to {@code id} — changes its features or names it as a value. */
    private static boolean refersTo(AbstractOperation op, ModelElementId id) {
        if (op instanceof FeatureOperation fo && fo.modelElementId().equals(id)) {
            return true;
        }
        return referencedIds(op).contains(id);
    }

    private static Set<ModelElementId> referencedIds(AbstractOperation op) {
        Set<ModelElementId> ids = new HashSet<>();
        if (op instanceof MReferenceMoveOperation mv) {
            ids.add(mv.value());
        } else if (op instanceof MultiReferenceOperation m) {
            ids.addAll(m.values());
        } else if (op instanceof SingleReferenceOperation sr) {
            if (sr.oldValue() != null) ids.add(sr.oldValue());
            if (sr.newValue() != null) ids.add(sr.newValue());
        }
        return ids;
    }

    private static boolean intersects(java.util.Collection<ModelElementId> a,
                                      java.util.Collection<ModelElementId> b) {
        for (ModelElementId id : a) {
            if (b.contains(id)) {
                return true;
            }
        }
        return false;
    }
}
