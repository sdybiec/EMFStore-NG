package com.vellum.workbench.ui.changetree;

import com.humanfactor.emf.repository.clientkit.sync.ChangeFilter;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Text;

/**
 * Builds the shared, filterable, <em>lazy</em> change tree the Commit / Sync, Update, and Compare dialogs all use
 * (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2), so the setup lives in one place: a search box over a
 * {@link SWT#VIRTUAL virtual} viewer with the {@link ChangeTreeContentProvider} and {@link ChangeTreeLabelProvider}.
 * Returns the container (filter box + tree) for the caller to place; the caller sets the layout data on it.
 */
final public class ChangeTree {

    /**
     * Above this many roots the first level is left collapsed: with a virtual tree only the visible rows materialize,
     * so a huge change set opens instantly, but auto-expanding thousands of roots would defeat that. A normal change
     * set stays comfortably under the limit and gets the expanded-at-a-glance view.
     */
    private static final int AUTO_EXPAND_LIMIT = 200;

    private ChangeTree() {
    }

    /** A filterable virtual change tree over {@code roots}; labels and filtering both resolve names through {@code names}. */
    public static Composite create(Composite parent, List<AbstractOperation> roots, NameResolver names) {
        Composite container = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        layout.verticalSpacing = 4;
        container.setLayout(layout);

        Text filter = new Text(container, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL | SWT.BORDER);
        filter.setMessage("Filter changes…");
        filter.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        // No hash lookup: the same element can appear under several operations (equal AffectedElement leaves), which
        // an element→widget map would collide on; the lazy tree is keyed by (parent, index), not element identity.
        TreeViewer viewer = new TreeViewer(container, SWT.VIRTUAL | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        viewer.getControl().setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        viewer.setContentProvider(new ChangeTreeContentProvider());
        viewer.setLabelProvider(new ChangeTreeLabelProvider(names));

        // A lazy/virtual tree filters by re-feeding the matching roots, not by a JFace ViewerFilter (which an
        // ILazyTreeContentProvider does not support). The match text is exactly what the tree renders.
        List<AbstractOperation> all = List.copyOf(roots);
        show(viewer, all);
        filter.addModifyListener(event -> show(viewer, ChangeFilter.apply(all, filter.getText(), names)));
        filter.addListener(SWT.Selection, event -> {
            if (event.detail == SWT.ICON_CANCEL) {
                filter.setText(""); // the search box's clear (×) button — reverts to the full tree
            }
        });
        return container;
    }

    private static void show(TreeViewer viewer, List<AbstractOperation> roots) {
        viewer.setInput(roots);
        if (roots.size() <= AUTO_EXPAND_LIMIT) {
            viewer.expandToLevel(2); // roots + each op's affected element / first-level sub-operations
        }
    }
}
