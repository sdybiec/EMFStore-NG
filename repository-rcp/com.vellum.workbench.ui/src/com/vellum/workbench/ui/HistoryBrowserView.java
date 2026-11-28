package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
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
import com.vellum.rcp.ui.ViewRefresh;
import com.vellum.rcp.ui.changetree.ChangeTreeLabelProvider;
import com.vellum.workbench.ui.handlers.CompareVersionsHandler;
import com.vellum.workbench.ui.preferences.PreferredChangeTreeSettings;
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
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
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

    /**
     * What a version row shows instead of its change package while that is being read.
     *
     * <p>Public, and here rather than on the content provider, for one reason: {@code HistoryTreePrototypeTest}
     * asserts that a version "expands into change rows", and it checks that by counting children. The
     * placeholder IS a child, so without a name the test could count it and pass on the thing that means the
     * rows have not arrived yet. One definition, read from both sides.
     */
    public static final String READING_CHANGES = "reading the change package…";

    public static final String ID = "com.vellum.workbench.ui.historyBrowser";

    private static final int BRANCH_COLUMN = 1; // the Branches column index — owner-drawn as the version graph

    private TreeViewer viewer;
    private ChangeTreeLabelProvider changeLabels; // renders the operation/element child rows (element-aware)
    private Image versionIcon;                     // the commit icon shown on a version row
    private HistoryGraphPainter graphPainter;      // paints the version graph in the Branches column
    private HistoryGraphLayout graphLayout;        // the current rows' graph geometry (rebuilt on every input)
    private HistoryModel history;
    private ProjectSpaceView boundProject; // the project the browser is currently showing history for, or null
    private ModelElementId elementScope;  // when set, only versions that touch this element are shown (§8)
    private String elementScopeLabel;
    private final Runnable changeListener = this::refreshRowsAsync;
    private final ISelectionListener selectionListener = this::onSelection;

    @Override
    public void createPartControl(Composite parent) {
        // A lazy/virtual tree: version rows are the roots, an expanded version's children are its change package's
        // operations (fetched on demand). Names in the change rows resolve by id (Phase 1); Phase 3 can enrich them.
        changeLabels = new ChangeTreeLabelProvider(NameResolver.byId(), new PreferredChangeTreeSettings());
        versionIcon = icon("icons/commit.svg");

        viewer = new TreeViewer(parent, SWT.VIRTUAL | SWT.BORDER | SWT.FULL_SELECTION | SWT.MULTI | SWT.V_SCROLL
                | SWT.H_SCROLL);
        Tree tree = viewer.getTree();
        tree.setHeaderVisible(true);
        tree.setLinesVisible(true);
        viewer.setContentProvider(new HistoryTreeContentProvider(this::operationsOf));

        changesColumn();
        graphColumn();       // "Branches" — owner-drawn version graph (Phase 2)
        commitMessageColumn();
        column("Author", 120, row -> row.entry().author());
        column("Tags", 140, row -> row.entry().isTagged() ? String.join(", ", row.entry().tags()) : "");

        // The version graph is painted directly in the Branches column cell (its label provider draws no text).
        graphPainter = new HistoryGraphPainter(tree.getDisplay());
        tree.addListener(SWT.PaintItem, this::paintGraph);
        tree.addListener(SWT.MeasureItem, this::measureGraph);

        getSite().getPage().addSelectionListener(selectionListener);
        showFor(currentSelection());
        createContextMenu();
        HideableColumns.install(tree, ID); // after the rows' menu, which a click below the header still gets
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

    /**
     * Paints one row of the version graph into the Branches cell. A version row draws its dot and edges; the Local
     * revision row draws its hollow local node; a change (operation) child row draws the pass-through lanes of the
     * version it belongs to, so the history line stays continuous through an expanded change package.
     */
    private void paintGraph(Event event) {
        if (event.index != BRANCH_COLUMN || graphLayout == null || graphPainter == null
                || !(event.item instanceof TreeItem item)) {
            return;
        }
        Object data = item.getData();
        if (data instanceof HistoryRow row) {
            HistoryGraphLayout.GraphNode node = graphLayout.nodeFor(row.entry().id());
            if (node != null) {
                graphPainter.paint(event.gc, item.getBounds(BRANCH_COLUMN), node, graphLayout.laneCount(),
                        row.entry().branch());
            }
            return;
        }
        if (data instanceof LocalRevisionRow) {
            graphPainter.paintLocal(event.gc, item.getBounds(BRANCH_COLUMN));
            return;
        }
        // A change child row: continue the enclosing version's pass-through lanes so the line does not break.
        HistoryGraphLayout.GraphNode enclosing = enclosingVersionNode(item);
        if (enclosing != null) {
            graphPainter.paintPassThrough(event.gc, item.getBounds(BRANCH_COLUMN), enclosing);
        }
    }

    /** Walks up from a change row to the version it expands from, and returns that version's graph node (or null). */
    private HistoryGraphLayout.GraphNode enclosingVersionNode(TreeItem item) {
        TreeItem parent = item.getParentItem();
        while (parent != null && !(parent.getData() instanceof HistoryRow)) {
            parent = parent.getParentItem();
        }
        if (parent != null && parent.getData() instanceof HistoryRow row) {
            return graphLayout.nodeFor(row.entry().id());
        }
        return null;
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
                if (element instanceof HistoryRow row) {
                    return versionLabel(row);
                }
                if (element instanceof LocalRevisionRow) {
                    return "Local revision";
                }
                return changeLabels.getText(element);
            }

            @Override
            public Image getImage(Object element) {
                return element instanceof HistoryRow || element instanceof LocalRevisionRow
                        ? versionIcon : changeLabels.getImage(element);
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

    /** The Commit Message column: the version's message, or a hint for the uncommitted Local revision row. */
    private void commitMessageColumn() {
        TreeViewerColumn col = new TreeViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText("Commit Message");
        col.getColumn().setWidth(300);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                if (element instanceof HistoryRow row) {
                    return row.entry().message();
                }
                return element instanceof LocalRevisionRow ? "(uncommitted changes)" : "";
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

    private ProjectSpaceView currentSelection() {
        return resolveProject(getSite().getPage().getSelection());
    }

    /** Resolves a workbench selection to the project it belongs to (a project node, or a node under one). */
    private static ProjectSpaceView resolveProject(org.eclipse.jface.viewers.ISelection selection) {
        if (selection instanceof IStructuredSelection structured && !structured.isEmpty()) {
            Object first = structured.getFirstElement();
            if (first instanceof ProjectSpaceView project) {
                return project;
            }
            if (first instanceof StructuredEntry entry) {
                return entry.project();
            }
        }
        return null;
    }

    /** Rebinds the history to {@code project} (or clears it), building the model from the connected session. */
    private void showFor(ProjectSpaceView project) {
        detachHistory();
        elementScope = null; // a fresh binding drops any element scope; scopeToElement re-applies after binding
        elementScopeLabel = null;
        boundProject = null;
        RepositorySession session = WorkbenchSession.repositorySession();
        if (project != null && session != null) {
            HistoryGateway gateway = session.history();
            try {
                // The base version comes from the durable handle, NOT project.open(): showFor runs on the UI thread
                // for every selection that lands on a project, and opening the project space here would materialize
                // the whole model's snapshot (replaying its pending log) on the UI thread — seconds of freeze for a
                // large model, just to read one VersionId. The handle carries the checked-out base version already;
                // use the live space only when it happens to be open (then it is free and exact).
                VersionId base = project.isOpen() ? project.open().baseVersion() : project.handle().baseVersion();
                // allBranches: the browser renders the whole version graph (every branch + merge), not one branch.
                history = new HistoryModel(gateway, project.projectId(), Branch.DEFAULT, base, true);
                history.addChangeListener(changeListener);
                boundProject = project;
                // The pull is off the display thread; the binding above is not, and must not be. showFor runs for
                // every selection that lands on a project, so a modal dialog would be wrong. Supersession keeps
                // clicking down a list of projects from painting one history per click in whatever order they
                // returned — but only the intermediate paint: this render is `ignored -> applyRows()`, which
                // re-reads the field below, so a stale pull repaints whatever is bound NOW. Measured, because
                // this comment used to claim supersession mattered here more than anywhere in the workbench:
                // with the generation check deleted the whole UI suite still passes. The lasting state is held
                // by the identity check in clearHistory, not by the seam.
                //
                // `pulled` is captured: detachHistory() may replace the field while this is in flight, and a stale
                // pull must refresh the model it was given rather than the one that is current when it lands.
                //
                // applyRows() below still runs now, against a model with no rows yet, and then again when the pull
                // lands — the model's own change listener calls refreshRowsAsync(). An empty table for the length
                // of one round trip is the cost, and it is the behaviour a lazy tree already has for its children.
                HistoryModel pulled = history;
                ViewRefresh.into(viewer.getControl(), "Reading the history of " + project.projectId() + "…",
                        () -> {
                            pulled.refresh();
                            return null;
                        },
                        ignored -> applyRows(),
                        // A project with no server history (e.g. never shared) shows no history, not an error.
                        unavailable -> clearHistory(pulled));
            } catch (RuntimeException failed) {
                // The binding itself failed — reading the base version, not the server.
                history = null;
            }
        }
        bindChangeLabels(); // resolve change-row names from the (now) bound project's model, if it is open
        applyRows();
    }

    /** Drops {@code stale} if it is still the bound model, after its pull could not reach the server. */
    private void clearHistory(HistoryModel stale) {
        if (history == stale) {
            detachHistory();
            boundProject = null;
        }
        applyRows();
    }

    /** The project whose history is currently shown, or {@code null} — the id an Open-Version action checks out from. */
    public ProjectSpaceView boundProject() {
        return boundProject;
    }

    /** Bind the browser to {@code project} explicitly — used by the Model Explorer's Show History action. */
    public void showProject(ProjectSpaceView project) {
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

    /**
     * Re-pulls the bound project's history — e.g. after a realtime auto-update advanced the server head.
     *
     * <p>Call from the display thread; the pull itself leaves it. This is the path a realtime update takes, so it
     * fires without anyone asking and must not open a dialog.
     */
    public void refresh() {
        HistoryModel pulled = history;
        if (pulled == null) {
            return;
        }
        ViewRefresh.into(viewer.getControl(), "Re-reading the project's history…",
                () -> {
                    pulled.refresh(); // re-pulls and fires the change listener → applyRows()
                    return null;
                },
                ignored -> applyRows(),
                unavailable -> applyRows());
    }

    /**
     * Scopes the browser to {@code element} within {@code project} — element-scoped history (drill-down §8): only the
     * versions whose change set touches the element are shown. Binds to the project first, so it applies regardless of
     * what the browser is currently showing.
     */
    public void scopeToElement(ProjectSpaceView project, ModelElementId element, String label) {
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

    /**
     * Whether an element scope is currently active — read by {@link com.vellum.workbench.ui.testers.HistoryScopeTester}
     * to enable <b>Show All Versions</b> only when there is a scope to clear.
     *
     * <p>It once said it "drives the clear action's visibility" while nothing called it at all: the
     * {@code clearElementScope} handler carried no {@code enabledWhen} and no {@code visibleWhen}, so the action was
     * offered on the full history too, where it is the no-op its handler documents. A sweep for public methods with no
     * call site is what surfaced that. It is {@code enabledWhen} rather than {@code visibleWhen} because the sibling
     * actions on this menu (Commit, Update, Compare) all grey out rather than vanish, and an action that disappears is
     * harder to find again than one that is visibly unavailable.
     *
     * <p><b>Nothing asks the {@code IEvaluationService} to re-evaluate this, on purpose.</b> The first cut of the
     * wiring did, with a javadoc explaining that the gate would otherwise go stale — and falsification showed the
     * claim was false: deleting that call left {@code HistoryScopeEnablementLiveTest} green, because
     * {@code clearElementScope} is contributed only to {@code popup:com.vellum.workbench.ui.historyBrowser}, and
     * Eclipse rebuilds a context menu's contributions every time it pops up, so the expression is evaluated fresh on
     * each show. The call would have been the very thing this wiring exists to remove: a line that reads as
     * load-bearing, is documented as load-bearing, and does nothing. It becomes necessary the day this command gains
     * a toolbar or main-menu contribution, whose enablement is cached rather than recomputed on open.
     */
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
        if (elementScope == null) {
            setInput(history.rows()); // already in hand — the pull put them there
            setContentDescription("");
            return;
        }
        // Off the display thread, and this is the heaviest read in the workbench. rowsInvolving asks, PER ROW,
        // whether that version's change set touches the element — one `changesBetween` round trip each — so a
        // hundred-version history scoped to one element was a hundred calls, all of them while the tree painted.
        // That is why this one was named a redesign rather than a wrapper, and the redesign turned out to be the
        // seam the views already had: the filter is a read, nobody asked for it (any change-listener fire
        // re-runs it), and a later scope must win over an earlier one.
        //
        // The subtitle says so while it runs, because N round trips is long enough to need saying.
        HistoryModel scoped = history;
        ModelElementId element = elementScope;
        String label = elementScopeLabel;
        setContentDescription("History of " + label + " — filtering…");
        ViewRefresh.into(viewer.getControl(), "Filtering the history to " + label + "…",
                () -> scoped.rowsInvolving(element),
                rows -> {
                    setInput(rows);
                    setContentDescription("History of " + label);
                },
                unavailable -> {
                    setInput(List.of());
                    setContentDescription("History of " + label);
                });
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
        graphLayout = HistoryGraphLayout.of(rows); // rebuild the graph geometry for the committed versions
        // Prepend the synthetic Local revision row when the bound project is open with uncommitted changes (Phase 3).
        List<Object> roots = new java.util.ArrayList<>(rows.size() + 1);
        LocalRevisionRow local = localRevision();
        if (local != null) {
            roots.add(local);
        }
        roots.addAll(rows);
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.setInput(roots);
        }
    }

    /** The uncommitted pending changes as a Local revision row, or {@code null} when there are none (or none visible). */
    private LocalRevisionRow localRevision() {
        // Only when the space is already open — showFor deliberately never materializes it just to read state.
        if (boundProject == null || !boundProject.isOpen() || elementScope != null) {
            return null;
        }
        var space = boundProject.open();
        return space.hasPendingOperations() ? new LocalRevisionRow(space.pendingOperations()) : null;
    }

    /** Rebinds the change-row labels to resolve element names from the open project's model, else by id (Phase 3). */
    private void bindChangeLabels() {
        NameResolver base = boundProject != null && boundProject.isOpen()
                ? NameResolver.forProject(boundProject.open().project())
                : NameResolver.byId();
        ChangeTreeLabelProvider previous = changeLabels;
        changeLabels = new ChangeTreeLabelProvider(base, new PreferredChangeTreeSettings());
        if (previous != null) {
            previous.dispose();
        }
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.refresh();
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
