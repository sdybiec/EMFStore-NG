package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

/**
 * Classifies a change {@link AbstractOperation} into its semantic {@link OperationKind} (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2) — the metamodel-agnostic mapping a UI keys an icon off. Kept SWT-free
 * and unit-tested so the (authored-not-compiled) RCP layer only chooses pixels, never re-derives the type logic.
 */
public final class OperationKinds {

    private OperationKinds() {
    }

    /** The kind of {@code op}. The {@code *Move*} operations are subclasses of the many-valued ops, so they are
     * matched first. */
    public static OperationKind classify(AbstractOperation op) {
        if (op instanceof CompositeOperation) {
            return OperationKind.COMPOSITE;
        }
        if (op instanceof CreateDeleteOperation createDelete) {
            return createDelete.isDelete() ? OperationKind.DELETE : OperationKind.CREATE;
        }
        if (op instanceof MReferenceMoveOperation || op instanceof MAttributeMoveOperation
                || op instanceof FeatureMapMoveOperation) {
            return OperationKind.MOVE; // a reorder within a many-valued feature (before the multi-* checks below)
        }
        if (op instanceof MultiReferenceOperation multiRef) {
            return multiRef.isAdd() ? OperationKind.ADD : OperationKind.REMOVE;
        }
        if (op instanceof MultiAttributeOperation multiAttr) {
            return multiAttr.isAdd() ? OperationKind.ADD : OperationKind.REMOVE;
        }
        if (op instanceof FeatureMapOperation featureMap) {
            return featureMap.isAdd() ? OperationKind.ADD : OperationKind.REMOVE;
        }
        if (op instanceof AttributeOperation || op instanceof SingleReferenceOperation || op instanceof MapOperation) {
            return OperationKind.SET;
        }
        return OperationKind.OTHER;
    }
}
