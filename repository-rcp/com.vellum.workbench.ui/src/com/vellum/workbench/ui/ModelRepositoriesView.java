package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.repo.ModelRepositoriesModel;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectEntry;
import java.util.List;
import java.util.function.Function;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.part.ViewPart;

/**
 * The Model Repositories view (M4; drill-down {@code vellum-rcp-model-repositories.md}): a table of the connected
 * server's projects — id, head version, and whether the project is checked out locally — over the kit's
 * {@link ModelRepositoriesModel}. It observes {@link WorkbenchSession#addSessionListener the session}: empty until a
 * user connects, then it builds the model from the published {@link RepositorySession} and the local
 * {@link WorkspaceModel} and refreshes when either changes. Presentation only; every decision (what the server holds,
 * which projects are local) is the view-model's.
 */
public final class ModelRepositoriesView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.modelRepositories";

    private TableViewer viewer;
    private ModelRepositoriesModel model;
    private final Runnable sessionListener = this::onSessionChangedAsync;
    private final Runnable modelListener = this::refreshRowsAsync;

    @Override
    public void createPartControl(Composite parent) {
        viewer = new TableViewer(parent, SWT.BORDER | SWT.FULL_SELECTION | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = viewer.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        viewer.setContentProvider(ArrayContentProvider.getInstance());

        column("Project", 240, RemoteProjectEntry::projectId);
        column("Head", 120, entry -> Hashes.shortHash(entry.remote().head().value()));
        column("Local", 140, entry -> entry.checkedOutLocally() ? "checked out" : "—");

        bindSession();
        WorkbenchSession.addSessionListener(sessionListener);
        createContextMenu();
        getSite().setSelectionProvider(viewer);
    }

    private void createContextMenu() {
        MenuManager menuManager = new MenuManager("#PopupMenu");
        menuManager.setRemoveAllWhenShown(true);
        menuManager.addMenuListener(manager ->
                // M4 actions (Checkout / Checkout Branch / Delete on server) target the additions group.
                manager.add(new Separator(IWorkbenchActionConstants.MB_ADDITIONS)));
        Menu menu = menuManager.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
        getSite().registerContextMenu(menuManager, viewer);
    }

    private void column(String title, int width, Function<RemoteProjectEntry, String> text) {
        TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof RemoteProjectEntry entry ? text.apply(entry) : "";
            }
        });
    }

    /** (Re)binds the view to the current session; called on startup and whenever the session changes. */
    private void bindSession() {
        detachModel();
        RepositorySession session = WorkbenchSession.repositorySession();
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (session == null || workspace == null) {
            model = null;
            setInput(List.of());
            return;
        }
        model = new ModelRepositoriesModel(session.connection(), session.repositories(), workspace);
        model.addChangeListener(modelListener);
        model.refresh();
        setInput(model.entries());
    }

    private void detachModel() {
        if (model != null) {
            model.removeChangeListener(modelListener);
            model = null;
        }
    }

    /** Refreshes the view; safe to call from the {@code refresh} action. */
    public void refresh() {
        if (model != null) {
            model.refresh();
            setInput(model.entries());
        }
    }

    private void onSessionChangedAsync() {
        runOnViewer(this::bindSession);
    }

    private void refreshRowsAsync() {
        runOnViewer(() -> {
            if (model != null) {
                setInput(model.entries());
            }
        });
    }

    private void setInput(List<RemoteProjectEntry> entries) {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.setInput(entries);
        }
    }

    private void runOnViewer(Runnable action) {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        viewer.getControl().getDisplay().asyncExec(() -> {
            if (!viewer.getControl().isDisposed()) {
                action.run();
            }
        });
    }

    @Override
    public void setFocus() {
        viewer.getControl().setFocus();
    }

    @Override
    public void dispose() {
        WorkbenchSession.removeSessionListener(sessionListener);
        detachModel();
        super.dispose();
    }
}
