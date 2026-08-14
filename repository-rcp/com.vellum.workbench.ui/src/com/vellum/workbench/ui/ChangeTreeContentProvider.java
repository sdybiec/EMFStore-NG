package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.sync.CommitPreview;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jface.viewers.ITreeContentProvider;

/**
 * The change tree behind the Commit / Sync dialogs (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2): the
 * canonized operations grouped by composite. Roots are the {@link CommitPreview}'s operations; a composite's children
 * are its {@linkplain AbstractOperation#subOperations() sub-operations}, and every operation with a target element
 * also gets a synthetic {@link AffectedElement} leaf (the mockup's bold element node under each change). Structure only
 * — the tree mirrors exactly what will be committed ("preview equals payload").
 */
final class ChangeTreeContentProvider implements ITreeContentProvider {

    @Override
    public Object[] getElements(Object input) {
        return input instanceof CommitPreview preview ? preview.operations().toArray() : new Object[0];
    }

    @Override
    public Object[] getChildren(Object node) {
        if (node instanceof AbstractOperation op) {
            List<Object> children = new ArrayList<>();
            if (op.modelElementId() != null) {
                children.add(new AffectedElement(op.modelElementId())); // the element the op acts on, first
            }
            children.addAll(op.subOperations()); // then the nested changes (composites)
            return children.toArray();
        }
        return new Object[0]; // an AffectedElement is a leaf
    }

    @Override
    public boolean hasChildren(Object node) {
        return node instanceof AbstractOperation op
                && (op.modelElementId() != null || !op.subOperations().isEmpty());
    }

    @Override
    public Object getParent(Object node) {
        return null; // not needed for a preview tree; reveal/expand work without it
    }
}
