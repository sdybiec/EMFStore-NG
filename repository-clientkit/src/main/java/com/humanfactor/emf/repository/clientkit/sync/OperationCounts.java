package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * The commit/update header counts (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2), computed over an
 * operation tree where a composite's children are its {@link AbstractOperation#subOperations()}:
 *
 * <pre>
 *   compositeCount(roots) = roots.size()                    // "Number of composite changes"
 *   overallCount(roots)   = Σ leafCount(op) over roots      // "Number of overall changes"
 *   leafCount(op)         = op has sub-ops ? Σ leafCount(child) : 1
 * </pre>
 */
public final class OperationCounts {

    private OperationCounts() {
    }

    /** Number of top-level (composite) changes — the size of the root list. */
    public static int composite(List<AbstractOperation> roots) {
        return roots.size();
    }

    /** Total number of leaf changes across the whole tree. */
    public static int overall(List<AbstractOperation> roots) {
        int total = 0;
        for (AbstractOperation op : roots) {
            total += leafCount(op);
        }
        return total;
    }

    /** Leaves under one operation: 1 for a primitive, else the sum over its sub-operations (recursive). */
    public static int leafCount(AbstractOperation op) {
        List<AbstractOperation> subs = op.subOperations();
        if (subs.isEmpty()) {
            return 1;
        }
        int total = 0;
        for (AbstractOperation child : subs) {
            total += leafCount(child);
        }
        return total;
    }
}
