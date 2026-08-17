package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout;
import com.humanfactor.emf.repository.clientkit.history.HistoryMarker;
import com.humanfactor.emf.repository.clientkit.history.HistoryModel;
import com.humanfactor.emf.repository.clientkit.history.HistoryRow;
import com.humanfactor.emf.repository.clientkit.history.VersionDiff;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.Hashes;
import com.vellum.workbench.ui.changetree.ChangeTreeLabelProvider;
import com.vellum.workbench.ui.handlers.CompareVersionsHandler;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.jface.viewers.TreeViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.ui.ISelectionListener;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.plugin.AbstractUIPlugin;

/**
 * The History Browser view (M7; drill-downs {@code vellum-rcp-history-browser.md} and, for this tree presentation,
 * {@code vellum-rcp-history-browser-tree.md} Phase 1): the version graph of the project selected in the Model
 * Explorer, over the kit's {@link HistoryModel}. It is a <em>lazy tree</em> — each version row (its short id with
 * HEAD/BASE markers, branch, message, author, tags) <em>expands into its own change package</em>, reusing the
 * commit/update change tree's operation subtree and element-aware labels; a version's operations are fetched only on
 * expansion (via {@link HistoryModel#compareSingle}). It follows the workbench selection and reads the connected
 * {@link RepositorySession}; with no connection or no project selected it is empty. Presentation only — the topology,
 * markers, and tags are all the view-model's.
 */
public final class HistoryBrowserView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.historyBrowser";

    private static final int BRANCH_COLUMN = 1; // the Branches column index — owner-drawn as the version graph

    private TreeViewer viewer;
    private ChangeTreeLabelProvider changeLabels; // renders the operation/element child rows (element-aware)
    private Image versionIcon;                     // the commit icon shown on a version row
    private HistoryGraphPainter graphPainter;      // paints the version graph in the Branches column
    private HistoryGraphLayout graphLayout;        // the current rows' graph geometry (rebuilt on every input)
    private HistoryModel history;
    private ProjectNode boundProject; // the project the browser is currently showing history for, or null
    private ModelElementId elementScope;  // when set, only versions that touch this element are shown (§8)
    private String elementScopeLabel;
    private final Runnable changeListener = this::refreshRowsAsync;
    private final ISelectionListener selectionListener = this::onSelection;

    @Override
    public void createPartControl(Composite parent) {
        // A lazy/virtual tree: version rows are the roots, an expanded version's children are its change package's
        // operations (fetched on demand). Names in the change rows resolve by id (Phase 1); Phase 3 can enrich them.
        changeLabels = new ChangeTreeLabelProvider(NameResolver.byId());
        versionIcon = icon("icons/commit.svg");

        viewer = new TreeViewer(parent, SWT.VIRTUAL | SWT.BORDER | SWT.FULL_SELECTION | SWT.MULTI | SWT.V_SCROLL
                | SWT.H_SCROLL);
        Tree tree = viewer.getTree();
        tree.setHeaderVisible(true);
        tree.setLinesVisible(true);
        viewer.setContentProvider(new HistoryTreeContentProvider(this::operationsOf));

        changesColumn();
        graphColumn();       // "Branches" — owner-drawn version graph (Phase 2)
        column("Commit Message", 300, row -> row.entry().message());
        column("Author", 120, row -> row.entry().author());
        column("Tags", 140, row -> row.entry().isTagged() ? String.join(", ", row.entry().tags()) : "");

        // The version graph is painted directly in the Branches column cell (its label provider draws no text).
        graphPainter = new HistoryGraphPainter(tree.getDisplay());
        tree.addListener(SWT.PaintItem, this::paintGraph);
        tree.addListener(SWT.MeasureItem, this::measureGraph);

        getSite().getPage().addSelectionListener(selectionListener);
        showFor(currentSelection());
        createContextMenu();
        getSite().setSelectionProvider(viewer);
    }

    /** The "Branches" column: text-free (its label provider yields ""), painted as the version graph in {@link #paintGraph}. */
    private void graphColumn() {
        TreeViewerColumn col = new TreeViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText("Branches");
        col.getColumn().setWidth(150);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return ""; // the graph (lanes, dots, edges, branch label) is owner-drawn
            }
        });
    }

    /** Paints one row of the version graph into the Branches cell; child (operation) rows leave it blank. */
    private void paintGraph(Event event) {
        if (event.index != BRANCH_COLUMN || graphLayout == null || graphPainter == null) {
            return;
        }
        if (!(event.item instanceof TreeItem item) || !(item.getData() instanceof HistoryRow row)) {
            return;
        }
        HistoryGraphLayout.GraphNode node = graphLayout.nodeFor(row.entry().id());
        if (node == null) {
            return;
        }
        Rectangle cell = item.getBounds(BRANCH_COLUMN);
        graphPainter.paint(event.gc, cell, node, graphLayout.laneCount(), row.entry().branch());
    }

    /** Reserves row height for the commit dot and a sensible width for the lanes + branch label. */
    private void measureGraph(Event event) {
        if (event.index != BRANCH_COLUMN) {
            return;
        }
        event.height = Math.max(event.height, 20);
        if (graphLayout != null) {
            event.width = Math.max(event.width, HistoryGraphPainter.lanesWidth(graphLayout.laneCount()) + 80);
        }
    }

    /** The version's own change set — the operations shown under its row. Fetched lazily by the content provider. */
    private List<AbstractOperation> operationsOf(VersionId version) {
        HistoryModel model = history;
        if (model == null) {
            return List.of();
        }
        VersionDiff diff = model.compareSingle(version);
        return diff == null ? List.of() : diff.operations();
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

    /** The version label for the tree's first column: any HEAD/BASE markers, then the short version id. */
    private static String versionLabel(HistoryRow row) {
        List<String> markers = new ArrayList<>(2);
        if (row.markers().contains(HistoryMarker.HEAD)) {
            markers.add("HEAD");
        }
        if (row.markers().contains(HistoryMarker.BASE)) {
            markers.add("BASE");
        }
        String id = Hashes.shortHash(row.entry().id().value());
        return markers.isEmpty() ? id : "[" + String.join(", ", markers) + "] " + id;
    }

    /**
     * The tree's first column ("Changes"): a version row shows its {@link #versionLabel} + commit icon; its expanded
     * children (operations, affected elements) are rendered by the reused {@link ChangeTreeLabelProvider}, so the
     * change rows read exactly like the Commit / Update / Compare surfaces (kind icons, element-aware sentences).
     */
    private void changesColumn() {
        TreeViewerColumn col = new TreeViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText("Changes");
        col.getColumn().setWidth(260);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof HistoryRow row ? versionLabel(row) : changeLabels.getText(element);
            }

            @Override
            public Image getImage(Object element) {
                return element instanceof HistoryRow ? versionIcon : changeLabels.getImage(element);
            }
        });
    }

    /** A version-only text column: it shows {@code text} for a version row and nothing for its change-row children. */
    private void column(String title, int width, Function<HistoryRow, String> text) {
        TreeViewerColumn col = new TreeViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof HistoryRow row ? text.apply(row) : "";
            }
        });
    }

    /** Lazily create an image for a bundle-relative icon path, or {@code null} when it cannot be loaded. */
    private static Image icon(String path) {
        ImageDescriptor descriptor = AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", path);
        return descriptor == null ? null : descriptor.createImage();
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
        graphLayout = HistoryGraphLayout.of(rows); // rebuild the graph geometry for the new row set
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
        if (changeLabels != null) {
            changeLabels.dispose(); // frees the change-row kind/type icons
        }
        if (versionIcon != null && !versionIcon.isDisposed()) {
            versionIcon.dispose();
        }
        super.dispose();
    }
}
