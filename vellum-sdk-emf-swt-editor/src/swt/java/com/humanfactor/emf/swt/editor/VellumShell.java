package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.window.Window;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabFolder2Adapter;
import org.eclipse.swt.custom.CTabFolderEvent;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Decorations;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.Shell;

/**
 * A minimal, RCP-like <em>plain SWT</em> application shell that hosts {@link VellumModelEditorView} — the tabbed
 * multi-editor variant (design note {@code docs/design/vellum-plain-swt.html}, "sample shell", Option B). It shows how
 * to integrate Vellum into a non-Eclipse SWT app by reproducing only the four things an RCP {@code WorkbenchWindow}
 * gives the editor:
 *
 * <ol>
 *   <li><b>a workspace navigator</b> — a {@link TableViewer} over {@link WorkspaceView#projects()} (name + a
 *       LOCAL/on-server state badge); double-click opens a project into a tab (or re-selects its existing tab);</li>
 *   <li><b>an editor area</b> — a {@link CTabFolder}, one closable tab per open project, each hosting a
 *       {@link VellumModelEditorView} tree;</li>
 *   <li><b>a shared viewer area</b> — one {@link VellumPropertySheet}, {@link VellumPropertySheet#setSource retargeted}
 *       to the active tab's editor and driven by that editor's tree selection (the RCP "Properties view follows the
 *       active part" behavior, done here with a small selection broker);</li>
 *   <li><b>a retargeted menu bar</b> — a dynamic <em>Model</em> menu filled from the active editor's
 *       {@link VellumEditingActions} (New Child/Sibling, Cut/Copy/Paste/Delete, Undo/Redo), plus a File menu whose
 *       Save/Close act on the active editor's {@code ProjectSpace} / the {@link WorkspaceView}.</li>
 * </ol>
 *
 * <p>The difference from the single-editor variant is exactly what the design note predicted: the editor and session
 * classes are unchanged; this shell adds only <b>active-part tracking</b> — on tab switch it retargets the property
 * sheet, the Model menu, and the window title to the newly active editor, and per-tab dirty state marks the tab title.
 * The SWT-free {@link VellumEditorSession} and {@link SwtUiExecutor} are reused as-is. Compiled only under the
 * {@code swt} Maven profile.
 */
public final class VellumShell {

    private static final String TITLE = "Vellum Model Editor";

    private final VellumEditorSession session;
    private final EPackage metamodel;
    private final VellumPropertySheet propertySheet = new VellumPropertySheet();
    private final Map<String, EditorTab> tabs = new LinkedHashMap<>();

    private Shell shell;
    private TableViewer navigator;
    private CTabFolder tabFolder;
    private VellumModelEditorView currentView; // the active tab's view, or null
    private AutoCloseable presenceSubscription; // repaints the "also here" decoration on peer changes

    private final IAction newModelAction = new Action("&New Model…") {
        @Override
        public void run() {
            String name = prompt("New Model", "Model name:", "New Library");
            if (name != null) {
                newModel(name);
            }
        }
    };
    private final IAction saveAction = new Action("&Save") {
        @Override
        public void run() {
            saveActive();
        }
    };
    private final IAction saveAsAction = new Action("Save &As…") {
        @Override
        public void run() {
            String name = prompt("Save As", "New model name:", activeBaseName() + " copy");
            if (name != null) {
                saveAsCopy(name);
            }
        }
    };
    private final IAction closeAction = new Action("&Close Model") {
        @Override
        public void run() {
            EditorTab active = activeTab();
            if (active != null) {
                closeTab(active);
            }
        }
    };
    private final IAction exitAction = new Action("E&xit") {
        @Override
        public void run() {
            if (shell != null) {
                shell.close();
            }
        }
    };
    private final IAction shareAction = new Action("&Share…") {
        @Override
        public void run() {
            if (shareActive()) {
                info("Share", activeBaseName() + " is now shared to the server.");
            }
        }
    };
    private final IAction commitAction = new Action("&Commit") {
        @Override
        public void run() {
            VellumConnection.CommitOutcome outcome = commitActive();
            if (outcome != null) {
                info("Commit", outcome.detail());
            }
        }
    };
    private final IAction updateAction = new Action("&Update") {
        @Override
        public void run() {
            VellumConnection.UpdateOutcome outcome = updateActive();
            if (outcome != null) {
                info("Update", outcome.detail());
            }
        }
    };
    private final IAction syncAction = new Action("S&ync (locked)") {
        @Override
        public void run() {
            VellumConnection.SyncOutcome outcome = syncActive();
            if (outcome != null) {
                info("Sync", outcome.detail());
            }
        }
    };

    public VellumShell(VellumEditorSession session, EPackage metamodel) {
        this.session = session;
        this.metamodel = metamodel;
        saveAction.setEnabled(false);
        saveAsAction.setEnabled(false);
        closeAction.setEnabled(false);
    }

    /** One open editor tab. */
    private record EditorTab(ProjectSpaceView project, String baseName, CTabItem item,
                             VellumModelEditorView view, VellumEmfEditingSession editing) {
        String projectId() {
            return project.projectId();
        }
    }

    // --- UI construction (separated from the event loop so a headless-under-xvfb test can drive it) -----------------

    /** Build the three panes and the menu bar into {@code parent} (whose Shell receives the menu bar). */
    public Control createContents(Composite parent) {
        this.shell = parent.getShell();
        parent.setLayout(new FillLayout());

        SashForm main = new SashForm(parent, SWT.HORIZONTAL);
        createNavigator(main);

        SashForm right = new SashForm(main, SWT.VERTICAL);
        Composite editorPane = titledPane(right, "Editors");
        tabFolder = new CTabFolder(editorPane, SWT.BORDER | SWT.CLOSE);
        tabFolder.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> onActiveTabChanged()));
        tabFolder.addCTabFolder2Listener(new CTabFolder2Adapter() {
            @Override
            public void close(CTabFolderEvent event) {
                EditorTab tab = tabByItem((CTabItem) event.item);
                if (tab != null) {
                    tabs.remove(tab.projectId());
                }
                // let the default disposal proceed, then recompute the active editor
                tabFolder.getDisplay().asyncExec(VellumShell.this::onActiveTabChanged);
            }
        });

        Composite viewerPane = titledPane(right, "Properties");
        propertySheet.createControl(viewerPane);
        right.setWeights(new int[] {68, 32});

        main.setWeights(new int[] {24, 76});

        buildMenuBar();
        updateTitle();

        // Presence (feature 3): repaint the "also here" decoration whenever a peer enters, moves, or leaves. The
        // callback is marshalled onto the UI thread — a real transport fires it off a WebSocket reader thread.
        presenceSubscription = session.presence().onChange(() -> session.ui().async(this::repaintPresence));
        shell.addDisposeListener(event -> closePresence());

        return main;
    }

    private void createNavigator(Composite parent) {
        Composite pane = paneWithHeader(parent, "Workspace");
        navigator = new TableViewer(pane, SWT.BORDER | SWT.FULL_SELECTION);
        navigator.getControl().setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        navigator.setContentProvider(ArrayContentProvider.getInstance());
        navigator.setLabelProvider(new LabelProvider() {
            @Override
            public String getText(Object element) {
                ProjectSpaceView p = (ProjectSpaceView) element;
                String text = p.localName() + "   [" + p.state() + "]";
                List<String> peers = session.presence().peersIn(p.projectId()); // feature 3: also-here at project level
                return peers.isEmpty() ? text : text + "   ● " + String.join(", ", peers);
            }
        });
        navigator.setInput(session.workspace().projects());
        navigator.addDoubleClickListener(event -> {
            Object first = ((IStructuredSelection) event.getSelection()).getFirstElement();
            if (first instanceof ProjectSpaceView project) {
                openProject(project);
            }
        });
    }

    private static Composite titledPane(Composite parent, String title) {
        Composite pane = paneWithHeader(parent, title);
        Composite content = new Composite(pane, SWT.NONE);
        content.setLayout(new FillLayout());
        content.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        return content;
    }

    private static Composite paneWithHeader(Composite parent, String title) {
        Composite pane = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        layout.verticalSpacing = 0;
        pane.setLayout(layout);
        Label header = new Label(pane, SWT.NONE);
        header.setText("  " + title);
        header.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        return pane;
    }

    private void buildMenuBar() {
        MenuManager bar = new MenuManager();

        MenuManager file = new MenuManager("&File");
        file.add(newModelAction);
        file.add(new Separator());
        file.add(saveAction);
        file.add(saveAsAction);
        file.add(closeAction);
        file.add(new Separator());
        file.add(exitAction);
        bar.add(file);

        // The retargeted editing menu: filled on demand from the active editor's VellumEditingActions.
        MenuManager model = new MenuManager("&Model");
        model.setRemoveAllWhenShown(true);
        model.addMenuListener(this::fillModelMenu);
        fillModelMenu(model); // seed so the bar item renders before its first show
        bar.add(model);

        // The sync menu: Share (promote a LOCAL project), Commit (push pending edits), Update (pull) — all through the
        // session's VellumConnection, disabled while offline. Enablement is recomputed on tab switch and on every edit.
        MenuManager vellum = new MenuManager("&Vellum");
        vellum.add(shareAction);
        vellum.add(new Separator());
        vellum.add(commitAction);   // optimistic push
        vellum.add(updateAction);   // optimistic pull
        vellum.add(new Separator());
        vellum.add(syncAction);     // pessimistic: locked update-then-commit
        bar.add(vellum);

        shell.setMenuBar(bar.createMenuBar((Decorations) shell));
        updateVellumActions();
    }

    private void fillModelMenu(IMenuManager manager) {
        if (currentView != null) {
            currentView.editingActions().fillContextMenu(manager);
        } else {
            Action none = new Action("(open a model first)") { };
            none.setEnabled(false);
            manager.add(none);
        }
    }

    // --- open / active-part tracking / save / close over the Vellum SDK ---------------------------------------------

    /** Open a project's model in a new editor tab, or re-select its tab if already open. */
    public void openProject(ProjectSpaceView project) {
        EditorTab existing = tabs.get(project.projectId());
        if (existing != null) {
            tabFolder.setSelection(existing.item());
            onActiveTabChanged();
            return;
        }

        VellumEmfEditingSession editing = session.editorFor(project, metamodel); // cached per project
        VellumModelEditorView view = new VellumModelEditorView(editing);

        CTabItem item = new CTabItem(tabFolder, SWT.NONE);
        item.setText(project.localName());
        Composite content = new Composite(tabFolder, SWT.NONE);
        content.setLayout(new FillLayout());
        view.createTree(content);
        item.setControl(content);

        EditorTab tab = new EditorTab(project, project.localName(), item, view, editing);
        tabs.put(project.projectId(), tab);

        // Presence (feature 3): enter the project, decorate elements peers are on, and publish this user's location as
        // the tree selection moves. No-op while presence is off (VellumPresence.NONE), so a plain editor is unchanged.
        VellumPresence presence = session.presence();
        if (presence.isEnabled()) {
            String projectId = project.projectId();
            view.enablePresenceDecoration(element -> peersOf(projectId, editing, element));
            view.onElementSelected(id -> presence.here(projectId, id));
            presence.enter(projectId);
            refreshNavigator(); // show this project's own "also here" once entered
        }

        // Selection broker: the active tab's tree selection drives the one shared property sheet.
        view.viewer().addSelectionChangedListener(event -> {
            if (isActive(tab)) {
                propertySheet.setInput(firstEObject(event.getSelection()));
            }
        });
        // Per-tab dirty marker (and the window title when active), marshalled onto the UI thread.
        editing.space().addChangeListener(() -> session.ui().async(() -> onDirtyChanged(tab)));

        tabFolder.setSelection(item);
        onActiveTabChanged();
    }

    /** Retarget the shared property sheet, the Model menu, the enablement, and the title to the active tab. */
    private void onActiveTabChanged() {
        EditorTab tab = activeTab();
        currentView = tab == null ? null : tab.view();
        if (tab == null) {
            propertySheet.setSource(null, null);
            propertySheet.setInput(null);
        } else {
            propertySheet.setSource(tab.editing().adapterFactory(), tab.editing().editingDomain());
            propertySheet.setInput(firstEObject(tab.view().viewer().getSelection()));
        }
        saveAction.setEnabled(tab != null);
        saveAsAction.setEnabled(tab != null);
        closeAction.setEnabled(tab != null);
        updateVellumActions();
        updateTitle();
    }

    private void saveActive() {
        EditorTab tab = activeTab();
        if (tab == null) {
            return;
        }
        tab.editing().space().canonizePending(); // collapse pending operations into canonical form
        session.workspace().persist();            // checkpoint workspace + project state
        onDirtyChanged(tab);
    }

    // --- Vellum sync (Share / Commit / Update) over the session's VellumConnection --------------------------------

    /** Recompute the Vellum menu enablement from the connection and the active project's state. */
    private void updateVellumActions() {
        boolean connected = session.connection().isConnected();
        EditorTab tab = activeTab();
        boolean onServer = tab != null && tab.project().state().isOnServer();
        shareAction.setEnabled(connected && tab != null && !onServer);
        commitAction.setEnabled(connected && onServer && tab.editing().space().hasPendingOperations());
        updateAction.setEnabled(connected && onServer);
        syncAction.setEnabled(connected && onServer); // locked update-then-commit — available whenever on-server
    }

    /** Promote the active LOCAL project to the server. Separated from the menu prompt so it is directly testable. */
    boolean shareActive() {
        EditorTab tab = activeTab();
        if (tab == null || !session.connection().share(tab.project())) {
            return false;
        }
        refreshNavigator();       // the node's state badge is now SHARED
        updateVellumActions();
        return true;
    }

    /** Commit the active editor's pending edits to the server. Separated from the menu so it is directly testable. */
    VellumConnection.CommitOutcome commitActive() {
        EditorTab tab = activeTab();
        if (tab == null) {
            return null;
        }
        VellumConnection.CommitOutcome outcome = session.connection().commit(tab.project(), "Commit from Vellum shell");
        onDirtyChanged(tab);      // pending was cleared on a successful commit
        return outcome;
    }

    /** Pull newer server versions into the active project. Separated from the menu so it is directly testable. */
    VellumConnection.UpdateOutcome updateActive() {
        EditorTab tab = activeTab();
        if (tab == null) {
            return null;
        }
        VellumConnection.UpdateOutcome outcome = session.connection().update(tab.project());
        if (outcome == null) {
            return null;
        }
        if (outcome.conflict() != null) {
            // Local edits collided with the incoming ones — resolve them side-by-side in the merge dialog.
            if (new MergeDialog(shell, outcome.conflict()).open() != Window.OK) {
                return new VellumConnection.UpdateOutcome(false, 0, "merge cancelled", null);
            }
            int merged = outcome.conflict().apply();
            rematerializeEditor(tab);
            updateVellumActions();
            return new VellumConnection.UpdateOutcome(false, merged, "merged " + merged + " change(s)", null);
        }
        if (outcome.applied() > 0) {
            rematerializeEditor(tab); // reflect the pulled operations in the open editor
            updateVellumActions();
        }
        return outcome;
    }

    /**
     * Pessimistic sync on the active project (spec §7.3): a server-locked update-then-commit in one step. Unlike the
     * optimistic {@link #updateActive()} + {@link #commitActive()} pair — where another writer can slip a commit in
     * between the pull and the push — the connection holds the project's lock across both, so the round is atomic. It
     * aborts (does not merge) on a hard conflict, asking the user to Update/resolve first. Separated from the menu so it
     * is directly testable.
     */
    VellumConnection.SyncOutcome syncActive() {
        EditorTab tab = activeTab();
        if (tab == null) {
            return null;
        }
        VellumConnection.SyncOutcome outcome = session.connection().sync(tab.project(), "Sync from Vellum shell");
        if (outcome == null) {
            return null;
        }
        if (outcome.pulled() > 0) {
            rematerializeEditor(tab); // the locked pull integrated newer server versions — reflect them
        }
        onDirtyChanged(tab);          // a successful sync committed the pending edits away
        updateVellumActions();
        return outcome;
    }

    // --- presence ("also here" decoration, feature 3) ---------------------------------------------------------------

    /** The other users present on {@code element} in {@code projectId}, resolving the element's Vellum id from its id-map. */
    private List<String> peersOf(String projectId, VellumEmfEditingSession editing, Object element) {
        if (!(element instanceof EObject object)) {
            return List.of();
        }
        String id = editing.resource().getID(object);
        if (id == null) {
            return List.of();
        }
        return session.presence().peersAt(projectId, ModelElementId.fromString(id));
    }

    /** Repaint the "also here" decoration across every open editor and the navigator (a peer entered, moved, or left). */
    private void repaintPresence() {
        for (EditorTab tab : tabs.values()) {
            tab.view().refreshPresenceDecoration();
        }
        refreshNavigator();
    }

    private void closePresence() {
        if (presenceSubscription != null) {
            try {
                presenceSubscription.close();
            } catch (Exception ignored) {
                // best-effort unsubscribe on shell dispose
            }
            presenceSubscription = null;
        }
    }

    /**
     * Re-render the open editor after an update applied incoming operations to the neutral {@code ProjectSpace}. It
     * repopulates the editor's EMF resource in place from the merged state (base + surviving pending), which — because
     * it never touches the command stack — is not re-recorded as a local edit, exactly the {@code applyIncoming}
     * contract. This is the {@code AutoUpdateReactions.reloadEditors} step, done directly for the sample shell.
     */
    private void rematerializeEditor(EditorTab tab) {
        VellumEmfEditingSession editing = tab.editing();
        Project display = editing.space().project().copy();
        for (AbstractOperation op : editing.space().pendingOperations()) {
            op.apply(display); // the base is server state; the surviving local edits sit on top
        }
        editing.resource().getContents().clear();
        new EmfModelMapper().toResource(EmfModelMapper.domainOnly(display), metamodel, editing.resource());
        tab.view().viewer().setInput(editing.resource());
        tab.view().refresh();
        onDirtyChanged(tab); // a merge that kept local edits leaves the project dirty again
        if (isActive(tab)) {
            propertySheet.setInput(null); // the previously-selected element instance was replaced
        }
    }

    private void info(String title, String message) {
        if (shell != null && !shell.isDisposed()) {
            MessageDialog.openInformation(shell, title, message);
        }
    }

    /**
     * Create a new LOCAL project holding an empty model (a bare {@code Library} root) and open it. New in Vellum terms
     * means a new {@link WorkspaceView#createLocal local project}; the user then adds content with Model &rArr; New
     * Child. Separated from the menu prompt so it is directly testable.
     */
    ProjectSpaceView newModel(String name) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(metamodel);
        String projectId = uniqueProjectId(name);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI(projectId + ".xmi"));

        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EObject library = EcoreUtil.create(libraryClass);
        library.eSet(libraryClass.getEStructuralFeature("name"), name);
        resource.setID(library, projectId);
        resource.getContents().add(library);

        ProjectSpaceView node = session.workspace().createLocal(projectId, name, mapper.toProject(resource));
        refreshNavigator();
        openProject(node);
        return node;
    }

    /**
     * Save As = copy the active editor's <em>current</em> model (including unsaved edits, read straight from its live
     * resource) into a new LOCAL project under {@code name}, and open that copy. The original project is untouched.
     * Separated from the menu prompt so it is directly testable.
     */
    ProjectSpaceView saveAsCopy(String name) {
        EditorTab active = activeTab();
        if (active == null) {
            return null;
        }
        EmfModelMapper mapper = new EmfModelMapper();
        Project copy = mapper.toProject(active.editing().resource());
        ProjectSpaceView node = session.workspace().createLocal(uniqueProjectId(name), name, copy);
        refreshNavigator();
        openProject(node);
        return node;
    }

    private String uniqueProjectId(String name) {
        java.util.Set<String> existing = session.workspace().projects().stream()
                .map(ProjectSpaceView::projectId).collect(java.util.stream.Collectors.toSet());
        String base = slug(name);
        String id = base;
        int suffix = 1;
        while (existing.contains(id)) {
            id = base + "-" + (++suffix);
        }
        return id;
    }

    private static String slug(String name) {
        String s = name.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        return s.isEmpty() ? "model" : s;
    }

    private void refreshNavigator() {
        if (navigator != null && !navigator.getControl().isDisposed()) {
            navigator.setInput(session.workspace().projects());
        }
    }

    private String activeBaseName() {
        EditorTab tab = activeTab();
        return tab == null ? "model" : tab.baseName();
    }

    private String prompt(String title, String message, String initial) {
        InputDialog dialog = new InputDialog(shell, title, message, initial, null);
        if (dialog.open() != Window.OK) {
            return null;
        }
        String value = dialog.getValue().trim();
        return value.isEmpty() ? null : value;
    }

    private void closeTab(EditorTab tab) {
        tabs.remove(tab.projectId());
        if (session.presence().isEnabled()) {
            session.presence().leave(tab.projectId()); // stop announcing this user in the closed project
        }
        if (tab.item() != null && !tab.item().isDisposed()) {
            tab.item().dispose(); // disposes the tab's control (and the editor tree) too
        }
        onActiveTabChanged();
        refreshNavigator();
    }

    private void onDirtyChanged(EditorTab tab) {
        if (tab.item().isDisposed()) {
            return;
        }
        boolean dirty = tab.editing().space().hasPendingOperations();
        tab.item().setText(tab.baseName() + (dirty ? " *" : ""));
        if (isActive(tab)) {
            updateVellumActions(); // Commit enablement depends on there being pending edits
            updateTitle();
        }
    }

    private void updateTitle() {
        if (shell == null || shell.isDisposed()) {
            return;
        }
        EditorTab tab = activeTab();
        StringBuilder title = new StringBuilder(TITLE);
        if (tab != null) {
            title.append("  —  ").append(tab.baseName());
            if (tab.editing().space().hasPendingOperations()) {
                title.append(" *");
            }
        }
        shell.setText(title.toString());
    }

    private EditorTab activeTab() {
        return tabFolder == null ? null : tabByItem(tabFolder.getSelection());
    }

    private boolean isActive(EditorTab tab) {
        return tabFolder != null && tabFolder.getSelection() == tab.item();
    }

    private EditorTab tabByItem(CTabItem item) {
        if (item == null) {
            return null;
        }
        return tabs.values().stream().filter(t -> t.item() == item).findFirst().orElse(null);
    }

    private static EObject firstEObject(ISelection selection) {
        if (selection instanceof IStructuredSelection structured
                && structured.getFirstElement() instanceof EObject element) {
            return element;
        }
        return null;
    }

    // --- test hooks -------------------------------------------------------------------------------------------------

    TableViewer navigator() {
        return navigator;
    }

    CTabFolder tabFolder() {
        return tabFolder;
    }

    VellumModelEditorView currentView() {
        return currentView;
    }

    VellumPropertySheet propertySheet() {
        return propertySheet;
    }

    void closeActiveEditor() {
        EditorTab active = activeTab();
        if (active != null) {
            closeTab(active);
        }
    }

    VellumEmfEditingSession activeEditing() {
        EditorTab active = activeTab();
        return active == null ? null : active.editing();
    }

    // --- runnable demo ----------------------------------------------------------------------------------------------

    /** Create the window, seed a demo workspace, and run the SWT event loop until the shell closes. */
    public static void main(String[] args) throws Exception {
        Display display = new Display();
        Path root = Files.createTempDirectory("vellum-shell-demo");
        EPackage metamodel = buildLibraryMetamodel();

        SwtUiExecutor ui = new SwtUiExecutor(display);
        VellumEditorSession session = new VellumEditorSession(ui, root);
        // A self-contained in-process stand-in for a server, so the Vellum menu (Share/Commit/Update) is live offline.
        session.connect(new InMemoryVellumConnection(session.workspace()));
        // Presence over an in-process hub — a single client sees no peers; TwoClientPresenceDemo wires a second one.
        session.presence(new InMemoryVellumPresence(new InMemoryPresenceHub(),
                System.getProperty("user.name", "you")));
        seedProject(session.workspace(), metamodel, "british-library", "British Library");
        seedProject(session.workspace(), metamodel, "bodleian-library", "Bodleian Library");

        VellumShell app = new VellumShell(session, metamodel);
        Shell shell = new Shell(display);
        shell.setSize(1100, 720);
        shell.setLayout(new FillLayout());
        app.createContents(shell);
        shell.open();

        while (!shell.isDisposed()) {
            if (!display.readAndDispatch()) {
                display.sleep();
            }
        }
        session.close();
        display.dispose();
    }

    /** Convenience seed used by the demo and the test's first project. */
    static ProjectSpaceView seedDemoProject(WorkspaceView workspace, EPackage metamodel) {
        return seedProject(workspace, metamodel, "british-library", "British Library");
    }

    /** Seed one LOCAL project holding a small Library model, so the demo shows content with no server. */
    static ProjectSpaceView seedProject(WorkspaceView workspace, EPackage metamodel, String projectId, String name) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI(projectId + ".xmi"));

        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EClass bookClass = (EClass) metamodel.getEClassifier("Book");
        EObject library = EcoreUtil.create(libraryClass);
        library.eSet(libraryClass.getEStructuralFeature("name"), name);
        @SuppressWarnings("unchecked")
        var books = (java.util.List<EObject>) library.eGet(libraryClass.getEStructuralFeature("books"));
        books.add(book(bookClass, "The Time Machine", "H. G. Wells"));
        books.add(book(bookClass, "Frankenstein", "Mary Shelley"));

        resource.setID(library, projectId);
        resource.setID(books.get(0), projectId + "-book-1");
        resource.setID(books.get(1), projectId + "-book-2");
        resource.getContents().add(library);

        Project base = mapper.toProject(resource);
        return workspace.createLocal(projectId, name, base);
    }

    private static EObject book(EClass bookClass, String title, String author) {
        EObject book = EcoreUtil.create(bookClass);
        book.eSet(bookClass.getEStructuralFeature("title"), title);
        book.eSet(bookClass.getEStructuralFeature("author"), author);
        return book;
    }

    /** A tiny Library/Book metamodel, built in code so the demo needs no .ecore on disk. */
    static EPackage buildLibraryMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/vellum-shell-demo");
        lib.setNsPrefix("lib");

        EClass book = f.createEClass();
        book.setName("Book");
        book.getEStructuralFeatures().add(attribute(f, "title"));
        book.getEStructuralFeatures().add(attribute(f, "author"));

        EClass library = f.createEClass();
        library.setName("Library");
        library.getEStructuralFeatures().add(attribute(f, "name"));
        EReference books = f.createEReference();
        books.setName("books");
        books.setEType(book);
        books.setContainment(true);
        books.setUpperBound(-1);
        library.getEStructuralFeatures().add(books);

        lib.getEClassifiers().add(book);
        lib.getEClassifiers().add(library);
        return lib;
    }

    private static EAttribute attribute(EcoreFactory f, String name) {
        EAttribute a = f.createEAttribute();
        a.setName(name);
        a.setEType(EcorePackage.Literals.ESTRING);
        return a;
    }
}
