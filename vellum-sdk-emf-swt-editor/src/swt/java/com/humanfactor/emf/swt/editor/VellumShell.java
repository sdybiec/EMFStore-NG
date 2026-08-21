package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;

import java.nio.file.Files;
import java.nio.file.Path;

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
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.TableViewer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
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
 * A minimal, RCP-like <em>plain SWT</em> application shell that hosts {@link VellumModelEditorView}, to demonstrate
 * integrating Vellum into a non-Eclipse SWT application (design note {@code docs/design/vellum-plain-swt.html},
 * "sample shell"). It reproduces only the four things an RCP {@code WorkbenchWindow} gives the editor and nothing else:
 *
 * <ol>
 *   <li><b>a workspace navigator</b> — a {@link TableViewer} over {@link WorkspaceView#projects()} (LOCAL vs on-server,
 *       with a state badge); double-click opens a project;</li>
 *   <li><b>an editor area</b> — one {@link VellumModelEditorView} tree at a time (this is the single-editor variant;
 *       the upgrade to a tabbed multi-editor area only adds active-part tracking, nothing in the editor changes);</li>
 *   <li><b>a viewer area</b> — the active editor's property table (its {@code createPropertyTable}), which the editor
 *       already keeps in sync with its own tree selection, so no separate selection service is needed here;</li>
 *   <li><b>a retargeted menu bar</b> — a dynamic <em>Model</em> menu filled from the active editor's
 *       {@link VellumEditingActions} (New Child/Sibling, Cut/Copy/Paste/Delete, Undo/Redo), plus a File menu whose
 *       Save/Close act on the Vellum {@code ProjectSpace} / {@link WorkspaceView}.</li>
 * </ol>
 *
 * <p>The genuinely SWT-free parts of the shell — the one {@link com.humanfactor.emf.swt.editor.VellumEditorSession}
 * (workspace + open-editor map + {@code UiExecutor} + admission + auto-update reactions) and {@link SwtUiExecutor} —
 * are reused unchanged; this class is just the presentation frame and the wiring of open/save/close onto them.
 * Compiled only under the {@code swt} Maven profile.
 */
public final class VellumShell {

    private static final String TITLE = "Vellum Model Editor";

    private final VellumEditorSession session;
    private final EPackage metamodel;

    private Shell shell;
    private TableViewer navigator;
    private Composite editorArea;
    private Composite viewerArea;

    private String currentProjectId;
    private VellumEmfEditingSession currentEditing;
    private VellumModelEditorView currentView;

    private final IAction saveAction = new Action("&Save") {
        @Override
        public void run() {
            saveCurrent();
        }
    };
    private final IAction closeAction = new Action("&Close Model") {
        @Override
        public void run() {
            closeCurrent();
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

    public VellumShell(VellumEditorSession session, EPackage metamodel) {
        this.session = session;
        this.metamodel = metamodel;
        saveAction.setEnabled(false);
        closeAction.setEnabled(false);
    }

    // --- UI construction (separated from the event loop so a headless-under-xvfb test can drive it) -----------------

    /** Build the three panes and the menu bar into {@code parent} (whose Shell receives the menu bar). */
    public Control createContents(Composite parent) {
        this.shell = parent.getShell();
        parent.setLayout(new FillLayout());

        SashForm main = new SashForm(parent, SWT.HORIZONTAL);
        createNavigator(main);

        SashForm right = new SashForm(main, SWT.VERTICAL);
        editorArea = titledPane(right, "Model");
        viewerArea = titledPane(right, "Properties");
        right.setWeights(new int[] {68, 32});

        main.setWeights(new int[] {24, 76});

        buildMenuBar();
        updateTitle();
        return main;
    }

    private void createNavigator(Composite parent) {
        Composite pane = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        layout.verticalSpacing = 0;
        pane.setLayout(layout);

        Label header = new Label(pane, SWT.NONE);
        header.setText("  Workspace");
        header.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        navigator = new TableViewer(pane, SWT.BORDER | SWT.FULL_SELECTION);
        navigator.getControl().setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        navigator.setContentProvider(ArrayContentProvider.getInstance());
        navigator.setLabelProvider(new LabelProvider() {
            @Override
            public String getText(Object element) {
                ProjectSpaceView p = (ProjectSpaceView) element;
                return p.localName() + "   [" + p.state() + "]";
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
        Composite pane = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        layout.verticalSpacing = 0;
        pane.setLayout(layout);

        Label header = new Label(pane, SWT.NONE);
        header.setText("  " + title);
        header.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Composite content = new Composite(pane, SWT.NONE);
        content.setLayout(new FillLayout());
        content.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        return content;
    }

    private void buildMenuBar() {
        MenuManager bar = new MenuManager();

        MenuManager file = new MenuManager("&File");
        file.add(saveAction);
        file.add(closeAction);
        file.add(new Separator());
        file.add(exitAction);
        bar.add(file);

        // The retargeted editing menu: filled on demand from the active editor's VellumEditingActions — the
        // de-workbenched EditingDomainActionBarContributor. This is the "menus follow the active editor" behavior RCP
        // gives you for free; here it is one menu listener.
        MenuManager model = new MenuManager("&Model");
        model.setRemoveAllWhenShown(true);
        model.addMenuListener(this::fillModelMenu);
        fillModelMenu(model); // seed so the bar item renders before its first show; refilled on every show
        bar.add(model);

        Menu menuBar = bar.createMenuBar((Decorations) shell);
        shell.setMenuBar(menuBar);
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

    // --- open / save / close over the Vellum SDK --------------------------------------------------------------------

    /** Open a project's model in the editor area (single-editor: replaces whatever was open). */
    public void openProject(ProjectSpaceView project) {
        if (project.projectId().equals(currentProjectId)) {
            return; // already the active editor
        }
        currentEditing = session.editorFor(project, metamodel); // cached per project in VellumEditorSession
        currentProjectId = project.projectId();
        currentView = new VellumModelEditorView(currentEditing);

        disposeChildren(editorArea);
        disposeChildren(viewerArea);
        currentView.createTree(editorArea);
        currentView.createPropertyTable(viewerArea);
        editorArea.layout();
        viewerArea.layout();

        // Title dirty marker follows the ProjectSpace pending log, marshalled onto the UI thread.
        currentEditing.space().addChangeListener(() -> session.ui().async(this::updateTitle));

        saveAction.setEnabled(true);
        closeAction.setEnabled(true);
        updateTitle();
    }

    private void saveCurrent() {
        if (currentEditing == null) {
            return;
        }
        currentEditing.space().canonizePending(); // collapse the pending operations into their canonical form
        session.workspace().persist();             // checkpoint the workspace + project state to disk
        updateTitle();
    }

    private void closeCurrent() {
        if (currentEditing == null) {
            return;
        }
        disposeChildren(editorArea);
        disposeChildren(viewerArea);
        editorArea.layout();
        viewerArea.layout();
        currentEditing = null;
        currentView = null;
        currentProjectId = null;
        saveAction.setEnabled(false);
        closeAction.setEnabled(false);
        updateTitle();
    }

    private void updateTitle() {
        if (shell == null || shell.isDisposed()) {
            return;
        }
        StringBuilder title = new StringBuilder(TITLE);
        if (currentProjectId != null && currentEditing != null) {
            String name = session.workspace().projects().stream()
                    .filter(p -> p.projectId().equals(currentProjectId))
                    .map(ProjectSpaceView::localName).findFirst().orElse(currentProjectId);
            title.append("  —  ").append(name);
            if (currentEditing.space().hasPendingOperations()) {
                title.append(" *");
            }
        }
        shell.setText(title.toString());
    }

    private static void disposeChildren(Composite composite) {
        for (Control child : composite.getChildren()) {
            child.dispose();
        }
    }

    // --- test hooks -------------------------------------------------------------------------------------------------

    TableViewer navigator() {
        return navigator;
    }

    VellumModelEditorView currentView() {
        return currentView;
    }

    Composite editorArea() {
        return editorArea;
    }

    // --- runnable demo ----------------------------------------------------------------------------------------------

    /** Create the window, seed a demo workspace, and run the SWT event loop until the shell closes. */
    public static void main(String[] args) throws Exception {
        Display display = new Display();
        Path root = Files.createTempDirectory("vellum-shell-demo");
        EPackage metamodel = buildLibraryMetamodel();

        SwtUiExecutor ui = new SwtUiExecutor(display);
        VellumEditorSession session = new VellumEditorSession(ui, root);
        seedDemoProject(session.workspace(), metamodel); // one LOCAL project so the navigator is not empty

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

    /** Seed one LOCAL project holding a small Library model, so the demo shows content with no server. */
    static ProjectSpaceView seedDemoProject(WorkspaceView workspace, EPackage metamodel) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("library.xmi"));

        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EClass bookClass = (EClass) metamodel.getEClassifier("Book");
        EObject library = EcoreUtil.create(libraryClass);
        library.eSet(libraryClass.getEStructuralFeature("name"), "British Library");
        @SuppressWarnings("unchecked")
        var books = (java.util.List<EObject>) library.eGet(libraryClass.getEStructuralFeature("books"));
        books.add(book(bookClass, "The Time Machine", "H. G. Wells"));
        books.add(book(bookClass, "Frankenstein", "Mary Shelley"));

        resource.setID(library, "library");
        resource.setID(books.get(0), "book-1");
        resource.setID(books.get(1), "book-2");
        resource.getContents().add(library);

        Project base = mapper.toProject(resource);
        return workspace.createLocal("sample-library", "British Library", base);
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
