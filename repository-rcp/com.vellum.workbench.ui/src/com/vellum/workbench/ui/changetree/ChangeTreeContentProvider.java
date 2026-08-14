package com.vellum.workbench.ui.changetree;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;
import org.eclipse.jface.viewers.ILazyTreeContentProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.Viewer;

/**
 * Lazy (virtual) content for the change tree behind the Commit / Sync / Update / Compare dialogs (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2): only the <em>visible</em> rows are ever materialized as tree
 * widgets, so a change set with thousands of operations opens instantly. The input is the list of operation roots
 * (a commit's pending, an update's incoming, a diff's operations); an operation's children are a synthetic
 * {@link AffectedElement} leaf (when it has a target element) followed by its
 * {@linkplain AbstractOperation#subOperations() sub-operations}. Each child is computed on demand by index — an
 * {@code O(1)} list lookup — never by walking the whole set.
 */
final class ChangeTreeContentProvider implements ILazyTreeContentProvider {

    private TreeViewer viewer;
    private List<?> roots = List.of();

    @Override
    public void inputChanged(Viewer newViewer, Object oldInput, Object newInput) {
        this.viewer = (TreeViewer) newViewer;
        this.roots = newInput instanceof List<?> list ? list : List.of();
    }

    @Override
    public void updateChildCount(Object element, int currentChildCount) {
        int count = childCount(element);
        if (count != currentChildCount) {
            viewer.setChildCount(element, count);
        }
    }

    @Override
    public void updateElement(Object parent, int index) {
        Object child = childAt(parent, index);
        if (child == null) {
            return;
        }
        viewer.replace(parent, index, child);
        viewer.setChildCount(child, childCount(child)); // so the row shows an expander only if it has children
    }

    @Override
    public Object getParent(Object element) {
        return null; // navigation-by-parent (reveal/select) is unused in the read-only preview dialogs
    }

    /** The child count of a node: the root list, an operation's element+sub-ops, or 0 for an element leaf. */
    private int childCount(Object node) {
        if (node instanceof AbstractOperation op) {
            return (op.modelElementId() != null ? 1 : 0) + op.subOperations().size();
        }
        if (node instanceof List<?> list) { // the input: the operation roots
            return list.size();
        }
        return 0; // an AffectedElement is a leaf
    }

    /** The {@code index}-th child of {@code parent} (affected element first, then sub-operations), or null. */
    private Object childAt(Object parent, int index) {
        if (parent instanceof List<?> list) {
            return index >= 0 && index < list.size() ? list.get(index) : null;
        }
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
