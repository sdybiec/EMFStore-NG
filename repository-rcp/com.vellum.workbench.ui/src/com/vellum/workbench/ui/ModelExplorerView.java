package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceListener;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.providers.WorkspaceContentProvider;
import com.vellum.workbench.ui.providers.WorkspaceLabelProvider;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.services.SpeculationService;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SessionListener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.ITreeViewerListener;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.TreeExpansionEvent;
import org.eclipse.jface.viewers.DecoratingLabelProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.ui.PlatformUI;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.part.ViewPart;
import org.eclipse.ui.plugin.AbstractUIPlugin;

/**
 * The workspace navigator (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7). A lazy {@link TreeViewer}
 * over the {@link WorkspaceView}; it refreshes on workspace events and exposes a context menu whose
 * {@code additions} group later milestones contribute Share/Checkout/Commit/Update/Permissions/Attach into,
 * without editing this view.
 *
 * <p>When the workspace holds no projects the view shows a discoverable empty-state hint (a {@link StackLayout}
 * swaps the tree for a panel) whose links run the onboarding commands by id — <em>Load Example: Gutenberg
 * Library</em> and <em>Connect</em> — so an evaluator never has to find the menu bar. Running the commands by id
 * keeps this bundle independent of the EMF integration bundle that defines the sample action.
 */
public final class ModelExplorerView extends ViewPart {

    public static final String ID = "com.vellum.workbench.ui.modelExplorer";

    private static final String LOAD_SAMPLE_COMMAND = "com.vellum.workbench.emf.loadSampleLibrary";
    private static final String CONNECT_COMMAND = "com.vellum.workbench.ui.connect";
    private static final String OPEN_MODEL_COMMAND = "com.vellum.workbench.emf.openModel";
    private static final String OPEN_ATTACHMENT_COMMAND = "com.vellum.workbench.ui.openAttachment";

    private Composite stack;
    private StackLayout stackLayout;
    private Composite emptyPane;
    private TreeViewer viewer;
    private WorkspaceView model;
    private WorkspaceListener listener;
    private SessionListener sessionListener;
    private AutoCloseable connectivitySubscription; // refreshes the sync-status badges when reachability flips
    private AutoCloseable syncStatusSubscription;   // refreshes badges on engine status changes (drain/conflict/sync)
    private AutoCloseable speculationSubscription;  // refreshes the "editing: …" decoration as peers type
    private boolean linkWithEditor;
    private IPartListener2 partListener;
    // Live dirty badge: a repaint subscribed to each open project's space, so an edit repaints the ">" / overlay marker
    // at once. Keyed by projectId and reconciled to the open projects on every refresh; a peek only, never an open.
    private final java.util.Map<String, ProjectSpace> dirtyWatched = new java.util.HashMap<>();
    private final Runnable dirtyRefresh = this::refreshAsync;

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new FillLayout());
        stack = new Composite(parent, SWT.NONE);
        stackLayout = new StackLayout();
        stack.setLayout(stackLayout);

        viewer = new TreeViewer(stack, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL);
        viewer.setContentProvider(new WorkspaceContentProvider());
        // Decorated, so Eclipse's lightweight decorators apply: who else is here is PresenceDecorator's, which a user
        // can switch off under Label Decorations.
        viewer.setLabelProvider(new DecoratingLabelProvider(new WorkspaceLabelProvider(),
                PlatformUI.getWorkbench().getDecoratorManager().getLabelDecorator()));
        viewer.setUseHashlookup(true);

        emptyPane = createEmptyPane(stack);

        createContextMenu();
        contributeToActionBars();
        getSite().setSelectionProvider(viewer);

        // Per-element presence: announce where the local user is as they navigate the tree, so peers see them "also
        // here" on the exact element (or at the project root when a project row — or nothing — is selected).
        viewer.addSelectionChangedListener(event -> announcePresenceLocation(event.getSelection()));

        // Activating a leaf row (double-click, or Enter) opens it: a model in an editor, a file through its OS default
        // application — the same paths as the context-menu "Open Model" / "Open Attachment". An OpenListener (not a raw
        // double-click listener) so keyboard activation works too, and so it coexists with the tree's native
        // expand/collapse on container rows.
        viewer.addOpenListener(event -> openActivatedNode(event.getSelection()));

        // Expanding a project materializes its space; refresh so the just-opened project's dirty badge subscribes for
        // live repaints (reconcileDirtyListeners) and shows its current state.
        viewer.addTreeListener(new ITreeViewerListener() {
            @Override
            public void treeExpanded(TreeExpansionEvent event) {
                refreshAsync();
            }

            @Override
            public void treeCollapsed(TreeExpansionEvent event) {
            }
        });

        // The advisor sets the workspace model in postStartup — after this view is built — so bind to whatever is
        // current now and re-bind whenever the session publishes it (or a connection appears/goes away).
        bindModel();
        sessionListener = this::onSessionChanged;
        WorkbenchSession.addSessionListener(sessionListener);
        // Refresh the sync-status badges when the engine reports a change (a background outbox drain, an update
        // conflict, a commit finishing). This subscription persists across reconnects, so it is not rebound per session.
        syncStatusSubscription = SyncEngineService.get().addStatusListener((projectId, status) -> refreshAsync());
        // Refresh the "also here" presence decoration as peers join/leave (Phase 5); also persists across reconnects.
        // And the speculation decoration as peers type, abandon or commit (§10.6). A separate
        // subscription because it is a separate channel a deployment can refuse independently.
        speculationSubscription = SpeculationService.get().addListener(this::refreshAsync);
    }

    /** The view's local affordances (toolbar + view menu): Refresh, Collapse All, and a Link-with-Editor toggle. */
    private void contributeToActionBars() {
        Action refresh = new Action("Refresh") {
            @Override
            public void run() {
                bindModel(); // re-fetch the model, re-pull directory listings, re-evaluate the empty-state pane
            }
        };
        refresh.setToolTipText("Refresh the workspace tree");
        refresh.setImageDescriptor(icon("icons/refresh.svg"));

        Action collapseAll = new Action("Collapse All") {
            @Override
            public void run() {
                viewer.collapseAll();
            }
        };
        collapseAll.setToolTipText("Collapse all projects");
        collapseAll.setImageDescriptor(icon("icons/collapse_all.svg"));

        Action linkAction = new Action("Link with Editor", IAction.AS_CHECK_BOX) {
            @Override
            public void run() {
                setLinkWithEditor(isChecked());
            }
        };
        linkAction.setToolTipText("Select the active editor's project in the tree");
        linkAction.setImageDescriptor(icon("icons/link_editor.svg"));

        IToolBarManager toolBar = getViewSite().getActionBars().getToolBarManager();
        toolBar.add(refresh);
        toolBar.add(collapseAll);
        toolBar.add(linkAction);

        IMenuManager viewMenu = getViewSite().getActionBars().getMenuManager();
        viewMenu.add(refresh);
        viewMenu.add(collapseAll);
        viewMenu.add(linkAction);
    }

    /** A view-affordance toolbar icon from this bundle's {@code icons/} folder, or {@code null} if it cannot load. */
    private static ImageDescriptor icon(String path) {
        return AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", path);
    }

    /** Turns Link-with-Editor on/off: installs a part listener that selects the active editor's project when on. */
    private void setLinkWithEditor(boolean enabled) {
        linkWithEditor = enabled;
        if (enabled) {
            if (partListener == null) {
                partListener = new IPartListener2() {
                    @Override
                    public void partActivated(IWorkbenchPartReference ref) {
                        linkToEditor(ref.getPart(false));
                    }

                    @Override
                    public void partBroughtToTop(IWorkbenchPartReference ref) {
                        linkToEditor(ref.getPart(false));
                    }
                };
                getSite().getPage().addPartListener(partListener);
            }
            linkToEditor(getSite().getPage().getActiveEditor()); // sync to whatever is active now
        } else if (partListener != null) {
            getSite().getPage().removePartListener(partListener);
            partListener = null;
        }
    }

    /**
     * Selects and reveals {@code node} in project {@code projectId}, expanding the folders above it: a project row for
     * {@code null} or a node the project no longer holds, otherwise the folder, model or file row. For the
     * Collaborators view, which shows where someone else is. Returns whether the project was found. On the UI thread.
     *
     * <p>A project that is not open here is only selected, never opened: placing a row inside it would mean
     * materialising the project, and nothing that merely shows a location should cost that.
     */
    public boolean reveal(String projectId, com.humanfactor.emf.repository.model.ModelElementId node) {
        if (model == null || viewer == null || viewer.getControl().isDisposed()) {
            return false;
        }
        ProjectSpaceView project = model.projects().stream()
                .filter(candidate -> candidate.projectId().equals(projectId)).findFirst().orElse(null);
        if (project == null) {
            return false;
        }
        java.util.List<Object> segments = new java.util.ArrayList<>();
        segments.add(project);
        if (node != null && project.isOpen()) {
            String parent = "";
            for (String name : project.directory().pathOf(node).split("/")) {
                if (name.isEmpty()) {
                    continue;
                }
                String here = parent.isEmpty() ? name : parent + "/" + name;
                java.util.Optional<com.humanfactor.emf.repository.client.workspace.directory.DirNode> child =
                        project.list(parent).stream().filter(candidate -> candidate.path().equals(here)).findFirst();
                if (child.isEmpty()) {
                    break; // reveal as far as the tree goes
                }
                segments.add(new StructuredEntry(project, child.get()));
                parent = here;
            }
        }
        org.eclipse.jface.viewers.TreePath path = new org.eclipse.jface.viewers.TreePath(segments.toArray());
        viewer.setSelection(new org.eclipse.jface.viewers.TreeSelection(path), true);
        return true;
    }

    /**
     * Selects (and reveals) the project the given editor is showing, when Link-with-Editor is on. Any editor on a
     * Vellum project counts, generated ones included ({@link com.vellum.workbench.ui.providers.EditorProjects}); it
     * used to follow only the editors this workbench built.
     */
    private void linkToEditor(IWorkbenchPart part) {
        if (!linkWithEditor || model == null || !(part instanceof org.eclipse.ui.IEditorPart)) {
            return;
        }
        String projectId = com.vellum.workbench.ui.providers.EditorProjects.projectOf(part);
        if (projectId == null) {
            return;
        }
        for (ProjectSpaceView node : model.projects()) {
            if (node.projectId().equals(projectId)) {
                viewer.setSelection(new StructuredSelection(node), true);
                return;
            }
        }
    }

    /**
     * Tell {@link PresenceService} where the local user is now, from the tree selection: a structure node announces
     * that element; a server project row announces the project root. A local project, a loading placeholder, or an
     * empty/multi selection leaves the last announced location in place (the user is still "there").
     */
    private void announcePresenceLocation(ISelection selection) {
        if (!(selection instanceof IStructuredSelection structured) || structured.size() != 1) {
            return;
        }
        Object first = structured.getFirstElement();
        if (first instanceof StructuredEntry entry && entry.project().state().isOnServer()) {
            PresenceService.get().announceHere(entry.project().projectId(), entry.node().id());
        } else if (first instanceof ProjectSpaceView project && project.state().isOnServer()) {
            PresenceService.get().announceHere(project.projectId(), null); // present at the project, no element
        }
    }

    /**
     * Opens the activated tree element by its kind: a {@link NodeKind#MODEL} node opens in an editor (the
     * {@code openModel} command), a {@link NodeKind#FILE} node opens through the OS default application (the
     * {@code openAttachment} command). A project or folder row does nothing here and leaves the tree's native
     * double-click behaviour (expand / collapse the container) untouched. The command runs <em>by id</em> against the
     * current selection — JFace has already made the activated element the selection — so each reuses its own handler
     * unchanged: {@code openModel}'s off-thread prepare, metamodel resolution, and prompt fallback; {@code
     * openAttachment}'s lazy blob fetch to a temp file. Both handlers themselves re-check the selection kind, so a
     * mismatched run is a harmless no-op.
     */
    private void openActivatedNode(ISelection selection) {
        if (!(selection instanceof IStructuredSelection structured)
                || structured.size() != 1
                || !(structured.getFirstElement() instanceof StructuredEntry entry)) {
            return;
        }
        switch (entry.node().kind()) {
            case MODEL -> runCommand(OPEN_MODEL_COMMAND);
            case FILE -> runCommand(OPEN_ATTACHMENT_COMMAND);
            default -> { /* project / folder rows: leave native expand/collapse to the tree */ }
        }
    }

    /** Session changes may arrive off the UI thread; marshal the re-bind onto the display. */
    private void onSessionChanged() {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        Display display = viewer.getControl().getDisplay();
        display.asyncExec(() -> {
            if (!viewer.getControl().isDisposed()) {
                bindModel();
            }
        });
    }

    /** (Re)binds the viewer and workspace listener to the current {@link WorkbenchSession#workspaceView()}. */
    private void bindModel() {
        WorkspaceView current = WorkbenchSession.workspaceView();
        if (model != null && listener != null) {
            model.removeListener(listener);
            listener = null;
        }
        model = current;
        viewer.setInput(model);
        if (model != null) {
            listener = event -> refreshAsync();
            model.addListener(listener);
        }
        rebindConnectivity();
        reconcileDirtyListeners();
        viewer.refresh();
        updateVisiblePane();
    }

    /**
     * (Re)subscribe to the current connection's {@link com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor
     * reachability} so the sync-status badges (a project turns <em>Offline</em> when the server drops, back to
     * <em>Modified</em>/<em>Synced</em> when it returns) refresh live. The monitor is per-connection, so this rebinds
     * whenever the session changes.
     */
    private void rebindConnectivity() {
        closeConnectivitySubscription();
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session != null && session.connectivity() != null) {
            connectivitySubscription = session.connectivity().addListener(state -> refreshAsync());
        }
    }

    private void closeConnectivitySubscription() {
        closeQuietly(connectivitySubscription);
        connectivitySubscription = null;
    }

    private static void closeQuietly(AutoCloseable subscription) {
        if (subscription != null) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // removing a listener never fails meaningfully
            }
        }
    }

    /** The "get started" panel shown when the workspace has no projects; its links drive the onboarding commands. */
    private Composite createEmptyPane(Composite parent) {
        Composite pane = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 20;
        layout.marginHeight = 20;
        layout.verticalSpacing = 8;
        pane.setLayout(layout);

        Label heading = new Label(pane, SWT.WRAP);
        heading.setText("No models in your workspace yet.");
        heading.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Link loadSample = new Link(pane, SWT.NONE);
        loadSample.setText("<a>Load a sample to get started</a> — the Gutenberg Library example.");
        loadSample.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        loadSample.addListener(SWT.Selection, e -> runCommand(LOAD_SAMPLE_COMMAND));

        Link connect = new Link(pane, SWT.NONE);
        connect.setText("Or <a>connect to a server</a> to check out an existing model.");
        connect.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        connect.addListener(SWT.Selection, e -> runCommand(CONNECT_COMMAND));

        return pane;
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

    /** Executes a workbench command by id (the empty-state links); reports a clear message if it can't run. */
    private void runCommand(String commandId) {
        IHandlerService handlers = getSite().getService(IHandlerService.class);
        if (handlers == null) {
            return;
        }
        try {
            handlers.executeCommand(commandId, null);
        } catch (Exception failed) { // ExecutionException / Not{Defined,Enabled,Handled}Exception
            MessageDialog.openError(getSite().getShell(), "Vellum",
                    "Could not run the action.\n\n" + failed.getMessage());
        }
    }

    private void refreshAsync() {
        if (viewer == null || viewer.getControl().isDisposed()) {
            return;
        }
        viewer.getControl().getDisplay().asyncExec(() -> {
            if (!viewer.getControl().isDisposed()) {
                reconcileDirtyListeners();
                viewer.refresh();
                updateVisiblePane();
            }
        });
    }

    /** Refreshes the tree on the UI thread — the M9 attachment actions call this after mutating the workspace. */
    public void refresh() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            reconcileDirtyListeners();
            viewer.refresh();
            updateVisiblePane();
        }
    }

    /**
     * Subscribe a repaint to each currently-open project's space so editing a model repaints its dirty badge at once,
     * and drop subscriptions for projects that closed or left the workspace. A peek only ({@link ProjectSpaceView#openedSpace})
     * — it never opens a project, so it does not defeat lazy loading. Runs on the UI thread as part of every refresh.
     */
    private void reconcileDirtyListeners() {
        java.util.Set<String> live = new java.util.HashSet<>();
        if (model != null) {
            for (ProjectSpaceView node : model.projects()) {
                ProjectSpace space = node.isOpen() ? node.openedSpace().orElse(null) : null;
                if (space == null) {
                    continue;
                }
                live.add(node.projectId());
                if (dirtyWatched.get(node.projectId()) != space) {
                    ProjectSpace previous = dirtyWatched.put(node.projectId(), space);
                    if (previous != null) {
                        previous.removeChangeListener(dirtyRefresh);
                    }
                    space.addChangeListener(dirtyRefresh);
                }
            }
        }
        dirtyWatched.entrySet().removeIf(entry -> {
            if (live.contains(entry.getKey())) {
                return false;
            }
            entry.getValue().removeChangeListener(dirtyRefresh);
            return true;
        });
    }

    private void clearDirtyListeners() {
        for (ProjectSpace space : dirtyWatched.values()) {
            space.removeChangeListener(dirtyRefresh);
        }
        dirtyWatched.clear();
    }

    /** Shows the tree once the workspace has projects, the get-started hint while it is empty. */
    private void updateVisiblePane() {
        if (stack == null || stack.isDisposed()) {
            return;
        }
        boolean empty = model == null || model.projects().isEmpty();
        stackLayout.topControl = empty ? emptyPane : viewer.getControl();
        stack.layout();
    }

    @Override
    public void setFocus() {
        viewer.getControl().setFocus();
    }

    @Override
    public void dispose() {
        if (sessionListener != null) {
            WorkbenchSession.removeSessionListener(sessionListener);
        }
        if (partListener != null && getSite() != null && getSite().getPage() != null) {
            getSite().getPage().removePartListener(partListener);
        }
        if (model != null && listener != null) {
            model.removeListener(listener);
        }
        closeConnectivitySubscription();
        closeQuietly(syncStatusSubscription);
        closeQuietly(speculationSubscription);
        clearDirtyListeners();
        super.dispose();
    }
}
