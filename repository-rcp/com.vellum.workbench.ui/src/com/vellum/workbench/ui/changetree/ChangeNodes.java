package com.vellum.workbench.ui.changetree;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * The operation subtree shared by every change tree — an operation's children are a synthetic
 * {@link AffectedElement} leaf (when it has a target element) followed by its
 * {@linkplain AbstractOperation#subOperations() sub-operations}. Both {@link ChangeTreeContentProvider} (the
 * Commit / Update / Compare tree) and the History Browser's version-expansion tree navigate operations through this
 * one place, so the two never drift. The roots above the operations differ per caller (a flat operation list here, a
 * list of history versions there), so this helper deliberately handles only operation and element nodes.
 */
public final class ChangeNodes {

    private ChangeNodes() {
    }

    /** The child count of an operation ({@code element? + sub-ops}); {@code 0} for an {@link AffectedElement} leaf. */
    public static int childCount(Object node) {
        if (node instanceof AbstractOperation op) {
            return (op.modelElementId() != null ? 1 : 0) + op.subOperations().size();
        }
        return 0; // an AffectedElement (or any leaf) has no children
    }

    /** The {@code index}-th child of an operation — its affected element first, then its sub-operations — or null. */
    public static Object childAt(Object parent, int index) {
        if (parent instanceof AbstractOperation op) {
            int elementSlots = op.modelElementId() != null ? 1 : 0;
            if (index < elementSlots) {
                return new AffectedElement(op.modelElementId());
            }
            List<AbstractOperation> subs = op.subOperations();
            int subIndex = index - elementSlots;
            return subIndex >= 0 && subIndex < subs.size() ? subs.get(subIndex) : null;
        }
        return null;
    }
}
