package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.WorkspaceListener;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.part.ViewPart;

/**
 * The workspace navigator (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7). A lazy {@link TreeViewer}
 * over the {@link WorkspaceModel}; it refreshes on workspace events and exposes a context menu whose
 * {@code additions} group later milestones contribute Share/Checkout/Commit/Update/Permissions/Attach into,
 * without editing this view.
 */
public final class ModelExplorerView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.modelExplorer";

    private TreeViewer viewer;
    private WorkspaceModel model;
    private WorkspaceListener listener;

    @Override
    public void createPartControl(Composite parent) {
        viewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new WorkspaceContentProvider());
        viewer.setLabelProvider(new WorkspaceLabelProvider());
        viewer.setUseHashlookup(true);

        model = WorkbenchSession.workspaceModel();
        viewer.setInput(model);

        if (model != null) {
            listener = event -> refreshAsync();
            model.addListener(listener);
        }

        createContextMenu();
        getSite().setSelectionProvider(viewer);
    }

    private void createContextMenu() {
        MenuManager menuManager = new MenuManager("#PopupMenu");
        menuManager.setRemoveAllWhenShown(true);
        menuManager.addMenuListener(this::fillContextMenu);
        Menu menu = menuManager.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
        getSite().registerContextMenu(menuManager, viewer);
    }

    private void fillContextMenu(IMenuManager manager) {
        // Milestone actions target the standard additions group (command contributions in plugin.xml).
        manager.add(new Separator(IWorkbenchActionConstants.MB_ADDITIONS));
    }

    private void refreshAsync() {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        viewer.getControl().getDisplay().asyncExec(() -> {
            if (!viewer.getControl().isDisposed()) {
                viewer.refresh();
            }
        });
    }

    /** Refreshes the tree on the UI thread — the M9 attachment actions call this after mutating the workspace. */
    public void refresh() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.refresh();
        }
    }

    @Override
    public void setFocus() {
        viewer.getControl().setFocus();
    }

    @Override
    public void dispose() {
        if (model != null && listener != null) {
            model.removeListener(listener);
        }
        super.dispose();
    }
}
