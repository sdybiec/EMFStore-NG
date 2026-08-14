package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.history.HistoryMarker;
import com.humanfactor.emf.repository.clientkit.history.HistoryModel;
import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.clientkit.history.VersionDiff;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.Hashes;
import com.vellum.workbench.ui.handlers.CompareVersionsHandler;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.List;
import java.util.function.Function;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.ISelectionListener;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.part.ViewPart;

/**
 * The History Browser view (M7; drill-down {@code vellum-rcp-history-browser.md}): the version graph of the project
 * selected in the Model Explorer, over the kit's {@link HistoryModel}. Each row shows the version's short id, its
 * HEAD/BASE marker, message, author, and any tags (M7 tag lanes). It follows the workbench selection and reads the
 * connected {@link RepositorySession}; with no connection or no project selected it is empty. Presentation only —
 * the topology, markers, and tags are all the view-model's.
 */
public final class HistoryBrowserView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.historyBrowser";

    private TableViewer viewer;
    private HistoryModel history;
    private ProjectNode boundProject; // the project the browser is currently showing history for, or null
    private ModelElementId elementScope;  // when set, only versions that touch this element are shown (§8)
    private String elementScopeLabel;
    private final Runnable changeListener = this::refreshRowsAsync;
    private final ISelectionListener selectionListener = this::onSelection;

    @Override
    public void createPartControl(Composite parent) {
        viewer = new TableViewer(parent, SWT.BORDER | SWT.FULL_SELECTION | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = viewer.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        viewer.setContentProvider(ArrayContentProvider.getInstance());

        column("Version", 110, row -> Hashes.shortHash(row.entry().id().value()));
        column("", 56, HistoryBrowserView::marker);
        column("Message", 320, row -> row.entry().message());
        column("Author", 120, row -> row.entry().author());
        column("Tags", 160, row -> row.entry().isTagged() ? String.join(", ", row.entry().tags()) : "");

        getSite().getPage().addSelectionListener(selectionListener);
        showFor(currentSelection());
        createContextMenu();
        getSite().setSelectionProvider(viewer);
    }

    private void createContextMenu() {
        MenuManager menuManager = new MenuManager("#PopupMenu");
        menuManager.setRemoveAllWhenShown(true);
        // The Compare action (and any future history actions) contribute to the additions group.
        menuManager.addMenuListener(manager -> manager.add(new Separator(IWorkbenchActionConstants.MB_ADDITIONS)));
        Menu menu = menuManager.createContextMenu(viewer.getControl());
        viewer.getControl().setMenu(menu);
        getSite().registerContextMenu(menuManager, viewer);
    }

    /**
     * Compares the given history rows over the bound model: one row compares against its parent (that version's own
     * change set), two rows compare the range (ordered older→newer by the model). Returns {@code null} when there is
     * no bound history or the selection is not one or two rows — the {@link CompareVersionsHandler} reports why.
     */
    public VersionDiff compare(List<HistoryRow> selected) {
        if (history == null || selected.isEmpty() || selected.size() > 2) {
            return null;
        }
        if (selected.size() == 1) {
            return history.compareSingle(selected.get(0).entry().id());
        }
        return history.compareRange(selected.get(0).entry().id(), selected.get(1).entry().id());
    }

    private static String marker(HistoryRow row) {
        if (row.markers().contains(HistoryMarker.HEAD)) {
            return "HEAD";
        }
        return row.markers().contains(HistoryMarker.BASE) ? "BASE" : "";
    }

    private void column(String title, int width, Function<HistoryRow, String> text) {
        TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof HistoryRow row ? text.apply(row) : "";
            }
        });
    }

    private void onSelection(IWorkbenchPart part, org.eclipse.jface.viewers.ISelection selection) {
        if (part != this) {
            showFor(resolveProject(selection));
        }
    }

    private ProjectNode currentSelection() {
        return resolveProject(getSite().getPage().getSelection());
    }

    /** Resolves a workbench selection to the project it belongs to (a project node, or a node under one). */
    private static ProjectNode resolveProject(org.eclipse.jface.viewers.ISelection selection) {
        if (selection instanceof IStructuredSelection structured && !structured.isEmpty()) {
            Object first = structured.getFirstElement();
            if (first instanceof ProjectNode project) {
                return project;
            }
            if (first instanceof StructuredEntry entry) {
                return entry.project();
            }
        }
        return null;
    }

    /** Rebinds the history to {@code project} (or clears it), building the model from the connected session. */
    private void showFor(ProjectNode project) {
        detachHistory();
        elementScope = null; // a fresh binding drops any element scope; scopeToElement re-applies after binding
        elementScopeLabel = null;
        boundProject = null;
        RepositorySession session = WorkbenchSession.repositorySession();
        if (project == null || session == null) {
            applyRows();
            return;
        }
        HistoryGateway gateway = session.history();
        try {
            // The base version comes from the durable handle, NOT project.open(): showFor runs on the UI thread for
            // every selection that lands on a project, and opening the project space here would materialize the whole
            // model's snapshot (replaying its pending log) on the UI thread — seconds of freeze for a large model,
            // just to read one VersionId. The handle carries the checked-out base version already; use the live space
            // only when it happens to be open (then it is free and exact).
            VersionId base = project.isOpen() ? project.open().baseVersion() : project.handle().baseVersion();
            history = new HistoryModel(gateway, project.projectId(), Branch.DEFAULT, base);
            history.addChangeListener(changeListener);
            history.refresh();
            boundProject = project;
            applyRows();
        } catch (RuntimeException failed) {
            // A project with no server history (e.g. never shared) simply shows no history rather than an error.
            history = null;
            applyRows();
        }
    }

    /** The project whose history is currently shown, or {@code null} — the id an Open-Version action checks out from. */
    public ProjectNode boundProject() {
        return boundProject;
    }

    /** Bind the browser to {@code project} explicitly — used by the Model Explorer's Show History action. */
    public void showProject(ProjectNode project) {
        showFor(project);
    }

    /** Tag {@code version} with {@code name} on the bound project and reload; no-op when nothing is bound. */
    public void tagVersion(VersionId version, String name) {
        if (history != null) {
            history.tagVersion(version, name); // reloads via the model's change listener → applyRows()
        }
    }

    /** Remove the named tag on the bound project and reload; returns whether it existed. */
    public boolean removeTag(String name) {
        return history != null && history.removeTag(name);
    }

    /** Re-pulls the bound project's history — e.g. after a realtime auto-update advanced the server head. UI-thread. */
    public void refresh() {
        if (history != null) {
            history.refresh(); // re-pulls and fires the change listener → applyRows()
        }
    }

    /**
     * Scopes the browser to {@code element} within {@code project} — element-scoped history (drill-down §8): only the
     * versions whose change set touches the element are shown. Binds to the project first, so it applies regardless of
     * what the browser is currently showing.
     */
    public void scopeToElement(ProjectNode project, ModelElementId element, String label) {
        showFor(project);
        if (history == null) {
            return; // the project has no history (never checked out) — nothing to scope
        }
        elementScope = element;
        elementScopeLabel = label;
        applyRows();
    }

    /** Clears any element scope, restoring the project's full history. */
    public void clearScope() {
        elementScope = null;
        elementScopeLabel = null;
        applyRows();
    }

    /** Whether an element scope is currently active (drives the clear action's visibility). */
    public boolean isElementScoped() {
        return elementScope != null;
    }

    /** Sets the viewer to the scoped or full row set, reflecting the active element scope in the view's subtitle. */
    private void applyRows() {
        if (history == null) {
            setInput(List.of());
            setContentDescription("");
            return;
        }
        if (elementScope != null) {
            setInput(history.rowsInvolving(elementScope));
            setContentDescription("History of " + elementScopeLabel);
        } else {
            setInput(history.rows());
            setContentDescription("");
        }
    }

    private void detachHistory() {
        if (history != null) {
            history.removeChangeListener(changeListener);
            history = null;
        }
    }

    private void refreshRowsAsync() {
        runOnViewer(this::applyRows);
    }

    private void setInput(List<HistoryRow> rows) {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.setInput(rows);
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
        getSite().getPage().removeSelectionListener(selectionListener);
        detachHistory();
        super.dispose();
    }
}
