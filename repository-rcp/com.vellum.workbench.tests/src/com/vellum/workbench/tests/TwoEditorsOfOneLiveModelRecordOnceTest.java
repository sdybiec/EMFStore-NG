package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>Two editors of one live model record each edit once, and either can close first</b> (the shared-model work's
 * slice 3). Runs only with live spaces on (the default; off with {@code -Dvellum.structuredSpaces=false}), like the
 * confinement control.
 *
 * <p>A live project holds every element of one metamodel in one resource, so two {@code Model} nodes of that
 * metamodel open two reflective editors on the same resource. Each editor used to own a recorder on what it showed,
 * which over a copy was its own; over the live model, two recorders on one resource would record every edit twice,
 * and the duplicate would be committed. {@code LiveModels} holds one editing domain, command stack and recorder per
 * live resource, counted, and this drives it: an edit from either editor is recorded once; the first editor closing
 * leaves the second recording; the last one closing takes the shared state down, so a reopened editor builds it
 * afresh and records once again.
 */
public final class TwoEditorsOfOneLiveModelRecordOnceTest extends WorkbenchBotTest {

    private static final String FIRST = "First Library";
    private static final String SECOND = "Second Library";

    @Test
    public void anEditInEitherEditorIsRecordedOnceAndEitherCanCloseFirst() {
        Assume.assumeTrue("live models are off", com.vellum.workbench.ui.session.WorkspaceProjections.liveSpaces());
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "two-live-editors");
        ProjectSpace space = provisionTwoModelsOfOneMetamodel(workspace, projectId);

        IEditorPart first = onUiThread((Result<IEditorPart>) () -> open(projectId, FIRST));
        IEditorPart second = onUiThread((Result<IEditorPart>) () -> open(projectId, SECOND));
        onUiThread((VoidResult) () -> {
            assertTrue("the space did not open as a live model, so this test tests nothing",
                    space.project() instanceof StructuredEmfProject);
            assertSame("the two editors of one live model do not share its editing domain",
                    domainOf(first), domainOf(second));
        });

        assertEquals("an edit in the first editor", 1, pendingGrowth(space, () -> retitle(first, "b1", "first's")));
        assertEquals("an edit in the second editor", 1, pendingGrowth(space, () -> retitle(second, "b1", "second's")));

        onUiThread((VoidResult) () -> page().closeEditor(first, false));
        assertEquals("an edit in the second editor after the first closed", 1,
                pendingGrowth(space, () -> retitle(second, "b1", "after the first closed")));

        onUiThread((VoidResult) () -> page().closeEditor(second, false));
        IEditorPart reopened = onUiThread((Result<IEditorPart>) () -> open(projectId, FIRST));
        onUiThread((VoidResult) () -> assertTrue("the reopened editor kept the closed editors' domain, so their "
                + "shared state was never taken down", domainOf(reopened) != domainOf(second)));
        assertEquals("an edit in an editor reopened after both closed", 1,
                pendingGrowth(space, () -> retitle(reopened, "b1", "reopened")));
        onUiThread((VoidResult) () -> page().closeEditor(reopened, false));
    }

    /** How many operations {@code edit} added to the pending list. */
    private static int pendingGrowth(ProjectSpace space, Runnable edit) {
        return onUiThread((Result<Integer>) () -> {
            int before = space.pendingOperations().size();
            edit.run();
            return space.pendingOperations().size() - before;
        });
    }

    private static void retitle(IEditorPart editor, String id, String title) {
        EditingDomain domain = domainOf(editor);
        domain.getCommandStack().execute(SetCommand.create(domain, shown(editor, id),
                EXTLibraryPackage.Literals.BOOK__TITLE, title));
    }

    private static EditingDomain domainOf(IEditorPart editor) {
        return ((IEditingDomainProvider) editor).getEditingDomain();
    }

    private static EObject shown(IEditorPart editor, String id) {
        for (Resource resource : domainOf(editor).getResourceSet().getResources()) {
            if (resource instanceof XMIResource xmi && xmi.getEObject(id) != null) {
                return xmi.getEObject(id);
            }
        }
        throw new AssertionError("the editor shows no element " + id);
    }

    private static IWorkbenchPage page() {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
    }

    private static IEditorPart open(String projectId, String model) {
        try {
            return page().openEditor(new ReflectiveModelEditorInput(projectId, model, EXTLibraryPackage.eNS_URI),
                    ModelEditorOpener.REFLECTIVE_EDITOR_ID);
        } catch (Exception opening) {
            throw new AssertionError("opening " + model + " failed: " + opening.getMessage(), opening);
        }
    }

    /** A library with book b1 under one Model node, and a second, empty library under another, both EXTLibrary. */
    private static ProjectSpace provisionTwoModelsOfOneMetamodel(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("two-editors.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName(FIRST);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        Book book = EXTLibraryFactory.eINSTANCE.createBook();
        book.setTitle("b1");
        resource.setID(book, "b1");
        library.getStock().add(book);
        Project project = mapper.toStructuredProject(resource, FIRST, EXTLibraryPackage.eNS_URI);
        onUiThread((VoidResult) () -> workspace.createLocal(projectId, projectId, project));
        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        onUiThread((VoidResult) () -> {
            EmfModelMapper.addEmptyModel(space, EXTLibraryPackage.eINSTANCE, EXTLibraryPackage.Literals.LIBRARY, "/",
                    SECOND);
            space.clearPending(); // the second model's creation is setup, not an edit under test
        });
        return space;
    }
}
