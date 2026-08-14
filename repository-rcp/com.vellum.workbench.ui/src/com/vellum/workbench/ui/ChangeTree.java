package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import java.util.List;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;

/**
 * Builds the shared, <em>lazy</em> change tree the Commit / Sync, Update, and Compare dialogs all use (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2), so the setup — a {@link SWT#VIRTUAL virtual} viewer, the
 * {@link ChangeTreeContentProvider} and {@link ChangeTreeLabelProvider}, and the auto-expand policy — lives in one
 * place. The caller sets the layout data on {@link TreeViewer#getControl()}.
 */
final class ChangeTree {

    /**
     * Above this many roots the first level is left collapsed: with a virtual tree only the visible rows materialize,
     * so a huge change set opens instantly, but auto-expanding thousands of roots would defeat that. A normal change
     * set stays comfortably under the limit and gets the expanded-at-a-glance view.
     */
    private static final int AUTO_EXPAND_LIMIT = 200;

    private ChangeTree() {
    }

    /** A virtual change tree over {@code roots} (the operation roots), labelling through {@code names}. */
    static TreeViewer create(Composite parent, List<?> roots, NameResolver names) {
        // No hash lookup: the same element can appear under several operations (two changes to one element ⇒ equal
        // AffectedElement leaves), which an element→widget map would collide on. The lazy tree is keyed by
        // (parent, index) via replace(), so it needs no such map; affected-element leaves never expand.
        TreeViewer viewer = new TreeViewer(parent, SWT.VIRTUAL | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        viewer.setContentProvider(new ChangeTreeContentProvider());
        viewer.setLabelProvider(new ChangeTreeLabelProvider(names));
        viewer.setInput(roots);
        if (roots.size() <= AUTO_EXPAND_LIMIT) {
            viewer.expandToLevel(2); // roots + each op's affected element / first-level sub-operations
        }
        return viewer;
    }
}
