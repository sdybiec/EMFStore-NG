package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * A metamodel-agnostic {@link OperationRenderer} (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2): a
 * composite is summarized by its leaf count, a primitive by its operation type and target element id. Adequate
 * for the operation trees before an element-aware renderer is contributed.
 */
public final class BasicOperationRenderer implements OperationRenderer {

    @Override
    public String label(AbstractOperation op) {
        List<AbstractOperation> subs = op.subOperations();
        if (!subs.isEmpty()) {
            int leaves = OperationCounts.overall(subs);
            return "Composite change (" + leaves + (leaves == 1 ? " change)" : " changes)");
        }
        String type = op.getClass().getSimpleName();
        ModelElementId id = op.modelElementId();
        return id != null ? type + " on " + id.value() : type;
    }
}
