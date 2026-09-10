package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.InMemoryProject;

import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;

import org.eclipse.jface.action.IAction;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Tree;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live SWT smoke test for {@link VellumModelEditorView} — compiled and run only under the {@code swt} profile, and only
 * with a display (headless CI wraps it in {@code xvfb-run}; without one the whole class {@code Assume}s out). It builds
 * the real EMF.Edit UI on a {@link Shell} — the {@code emf.edit.ui} tree with ItemProvider labels/icons, the standalone
 * JFace property table with a cell editor, and the {@link VellumEditingActions} group (the de-workbenched
 * {@code EditingDomainActionBarContributor}) — then selects elements and edits through the command stack, proving the
 * wiring runs, not just compiles. This is the piece the headless {@code VellumEmfEditingSessionSmokeTest} cannot cover.
 */
class VellumModelEditorViewSwtSmokeTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private Display display;
    private Shell shell;
    private EStructuralFeature title;
    private XMIResource resource;
    private VellumEmfEditingSession session;

    @BeforeEach
    void setUp() {
        try {
            display = Display.getDefault();
        } catch (SWTError noDisplay) {
            Assumptions.abort("no SWT display available (run under xvfb): " + noDisplay.getMessage());
        } catch (LinkageError noNativeSwt) {
            // A missing *display* is an SWTError. A missing SWT NATIVE LIBRARY is not: it surfaces as
            // UnsatisfiedLinkError inside Display's static initializer — so ExceptionInInitializerError on the
            // first touch and NoClassDefFoundError on every one after, both LinkageErrors and neither an SWTError.
            // Catching only SWTError made this class ERROR rather than skip on any box without the GTK/Cocoa
            // natives, which is most containers, while the README promised `-Pswt test` stayed green headless.
            // Kept distinct from the branch above because the two need different fixes: install a display, or
            // install the platform's SWT fragment.
            Assumptions.abort("SWT native library unavailable on this platform (the OS-specific SWT fragment is "
                    + "missing or cannot load here): " + noNativeSwt);
        }
        shell = new Shell(display);
        shell.setLayout(new FillLayout());

        EPackage lib = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(lib);
        resource = (XMIResource) rs.createResource(URI.createURI("library.xmi"));

        // A Library (root) containing one Book — so the tree offers a New Child (Book under Library) and, on the Book,
        // a New Sibling (another Book in the same containment).
        EClass libraryClass = (EClass) lib.getEClassifier("Library");
        EObject library = EcoreUtil.create(libraryClass);
        EObject book = EcoreUtil.create((EClass) lib.getEClassifier("Book"));
        @SuppressWarnings("unchecked")
        var books = (List<EObject>) library.eGet(libraryClass.getEStructuralFeature("books"));
        books.add(book);
        resource.setID(library, "library");
        resource.setID(book, "book");
        resource.getContents().add(library);

        session = new VellumEmfEditingSession(new ProjectSpace("p", new InMemoryProject()), resource);
    }

    @AfterEach
    void tearDown() {
        if (shell != null && !shell.isDisposed()) {
            shell.dispose();
        }
        pumpEvents();
    }

    @Test
    void treeAndPropertySheetRenderAndEditThroughEditUi() {
        VellumModelEditorView view = new VellumModelEditorView(session);

        Control tree = view.createTree(shell);          // AdapterFactoryContentProvider/LabelProvider (icons)
        Control props = view.createPropertyTable(shell); // standalone property table (JFace cell editor)
        shell.open();
        pumpEvents();

        assertNotNull(tree);
        assertNotNull(props);
        assertFalse(view.viewer().getControl().isDisposed(), "the tree viewer control should be created");

        // The model's single root (the Library) is rendered by the ItemProviders.
        Tree swtTree = (Tree) view.viewer().getControl();
        assertEquals(1, swtTree.getItemCount(), "the Library root should render in the tree");

        // Select the Book — drives the property table (the element's IItemPropertyDescriptors) and the presence hook.
        EObject book = resource.getEObject("book");
        view.viewer().setSelection(new StructuredSelection(book), true);
        pumpEvents();

        assertTrue(view.propertyTable().getTable().getItemCount() >= 1,
                "the selected element's properties (e.g. 'title') should render in the property table");
        assertFalse(view.undoAction().isEnabled(), "nothing to undo before the first edit");

        // Edit through the command stack — the same path a cell editor or the New Child menu takes.
        session.commandStack().execute(SetCommand.create(session.editingDomain(), book, title, "EMF"));
        view.refresh(); // re-evaluates the Undo/Redo actions
        pumpEvents();

        assertTrue(session.space().hasPendingOperations(), "the edit is recorded to the ProjectSpace");
        assertTrue(view.undoAction().isEnabled(), "the Undo action reflects the recorded edit");

        view.undoAction().run(); // exercise the edit.ui UndoAction end to end
        pumpEvents();
        assertFalse(view.redoAction() == null, "a Redo action exists after an undo");
    }

    /**
     * The {@link VellumEditingActions} group ports the generated {@code EditingDomainActionBarContributor}'s
     * selection→descriptors→actions machinery: selecting the Library yields a <em>New Child</em> (Book), and selecting
     * the Book yields a <em>New Sibling</em> (Book) — each a {@code CreateChild/SiblingAction} that carries the label and
     * <em>icon</em> its ItemProvider supplies.
     */
    @Test
    void createChildAndSiblingActionsCarryLabelsAndIcons() {
        VellumModelEditorView view = new VellumModelEditorView(session);
        view.createTree(shell);
        shell.open();
        pumpEvents();

        EObject library = resource.getEObject("library");
        EObject book = resource.getEObject("book");

        // Selecting the container offers New Child actions (the contributor's getNewChildDescriptors(object, null)).
        view.viewer().setSelection(new StructuredSelection(library), true);
        pumpEvents();
        List<IAction> childActions = view.editingActions().createChildActions();
        assertFalse(childActions.isEmpty(), "the Library should offer at least one New Child action (Book)");
        assertActionsHaveLabelsAndIcons(childActions, "New Child");

        // Selecting a contained element offers New Sibling actions (getNewChildDescriptors(null, object)).
        view.viewer().setSelection(new StructuredSelection(book), true);
        pumpEvents();
        List<IAction> siblingActions = view.editingActions().createSiblingActions();
        assertFalse(siblingActions.isEmpty(), "the Book should offer at least one New Sibling action (Book)");
        assertActionsHaveLabelsAndIcons(siblingActions, "New Sibling");
    }

    private static void assertActionsHaveLabelsAndIcons(List<IAction> actions, String kind) {
        for (IAction action : actions) {
            assertNotNull(action.getText(), kind + " action should have a label");
            assertFalse(action.getText().isBlank(), kind + " action label should be non-blank (from the ItemProvider)");
            assertNotNull(action.getImageDescriptor(), kind + " action should carry an icon (from the ItemProvider)");
        }
    }

    private void pumpEvents() {
        if (display == null || display.isDisposed()) {
            return;
        }
        while (display.readAndDispatch()) {
            // drain queued asyncExec refreshes
        }
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/swt-view-test");
        lib.setNsPrefix("lib");

        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute t = f.createEAttribute();
        t.setName("title");
        t.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(t);

        EClass library = f.createEClass();
        library.setName("Library");
        EAttribute name = f.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        library.getEStructuralFeatures().add(name);
        EReference books = f.createEReference();
        books.setName("books");
        books.setEType(book);
        books.setContainment(true);
        books.setUpperBound(-1);
        library.getEStructuralFeatures().add(books);

        lib.getEClassifiers().add(book);
        lib.getEClassifiers().add(library);
        this.title = t;
        return lib;
    }
}
