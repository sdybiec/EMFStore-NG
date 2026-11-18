package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import com.vellum.workbench.emf.VellumLiveResourceFactory;
import com.vellum.workbench.emf.VellumModelUri;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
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
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>A generated editor borrows the live model, gives it back when it closes, and the two kinds of editor take turns
 * with it</b> (the shared-model work's slice 4). Runs only with live spaces on: the default, off with
 * {@code -Dvellum.structuredSpaces=false}.
 *
 * <p>A generated editor builds its own resource set and command stack, and a resource belongs to one resource set, so
 * the {@code vellum:} factory lends it the space's live resource: EMF moves the resource into the editor's set, and it
 * moves home when the editor closes. While it is lent the editor's objects are the space's, and an edit is recorded
 * once. A live model is edited in one kind of editor at a time, so that its edits have one recorder: the reflective
 * editor is refused while the model is lent, and the generated one while the reflective one holds it.
 *
 * <p>And a loan nobody returns does not stand: a resource set of no editor's borrows the model first, and the
 * generated editor must still open, because a loan whose holder is not an open editor is taken back before it can
 * refuse anything.
 */
public final class AGeneratedEditorBorrowsTheLiveModelTest extends WorkbenchBotTest {

    private static final String MODEL = "Borrowed Library";

    @Test
    public void theGeneratedEditorBorrowsTheLiveModelAndTheTwoKindsTakeTurns() {
        Assume.assumeTrue("live models are off", com.vellum.workbench.ui.session.WorkspaceProjections.liveSpaces());
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "borrowed-live-model");
        provision(workspace, projectId);
        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        XMIResource live = onUiThread((Result<XMIResource>) () -> {
            assertTrue("the space did not open as a live model, so this test tests nothing",
                    space.project() instanceof StructuredEmfProject);
            return ((StructuredEmfProject) space.project()).resourceFor(EXTLibraryPackage.eNS_URI);
        });
        ResourceSet home = onUiThread((Result<ResourceSet>) live::getResourceSet);
        URI homeUri = onUiThread((Result<URI>) live::getURI);

        // A stray borrower: a resource set of no editor's asks the factory, and nothing will ever close to return the
        // loan. Before healing, it would have stood for the session and refused the generated editor below.
        onUiThread((VoidResult) () -> {
            ResourceSet stray = new ResourceSetImpl();
            stray.getResourceFactoryRegistry().getProtocolToFactoryMap()
                    .put(VellumModelUri.SCHEME, new VellumLiveResourceFactory());
            stray.getResource(VellumModelUri.of(projectId, MODEL, EXTLibraryPackage.eNS_URI), true);
            assertSame("the ground: a stray resource set borrowed the live model", stray, live.getResourceSet());
        });

        // Borrowed: the generated editor's set holds the space's own resource, under the vellum: URI it asked for.
        IEditorPart generated = onUiThread((Result<IEditorPart>) () -> opened(() -> openGenerated(projectId)));
        onUiThread((VoidResult) () -> {
            assertTrue("the opener did not choose the generated editor", !(generated
                    instanceof com.vellum.workbench.emf.ReflectiveModelEditor));
            assertSame("the generated editor does not hold the space's live resource", live,
                    domainOf(generated).getResourceSet().getResources().get(0));
            assertSame("the live resource is not in the generated editor's resource set",
                    domainOf(generated).getResourceSet(), live.getResourceSet());
            assertEquals("the lent resource is not under the vellum: URI", "vellum", live.getURI().scheme());
        });
        assertEquals("an edit in the generated editor on the live model", 1,
                pendingGrowth(space, () -> retitle(generated, live, "generated's")));
        onUiThread((VoidResult) () -> assertEquals("the edit did not reach the space's model", "generated's",
                ((Book) live.getEObject("b1")).getTitle()));

        // Its turn: the reflective editor is refused while the model is lent.
        assertRefused("the reflective editor opened a model lent to a generated editor",
                () -> openReflective(projectId));

        // Given back: home set and URI restored, and the reflective editor now opens on it and records once.
        onUiThread((VoidResult) () -> page().closeEditor(generated, false));
        onUiThread((VoidResult) () -> {
            assertSame("closing the generated editor did not send the live resource home", home, live.getResourceSet());
            assertEquals("the live resource did not get its own URI back", homeUri, live.getURI());
            assertSame("the space's live resource was replaced", live,
                    ((StructuredEmfProject) space.project()).resourceFor(EXTLibraryPackage.eNS_URI));
        });
        IEditorPart reflective = onUiThread((Result<IEditorPart>) () -> opened(() -> openReflective(projectId)));
        assertEquals("an edit in the reflective editor after the generated one gave the model back", 1,
                pendingGrowth(space, () -> retitle(reflective, live, "reflective's")));

        // And the other way round: the generated editor is refused while the reflective one holds the model.
        assertRefused("a generated editor borrowed a model the reflective editor holds",
                () -> openGenerated(projectId));
        onUiThread((VoidResult) () -> page().closeEditor(reflective, false));
        IEditorPart again = onUiThread((Result<IEditorPart>) () -> opened(() -> openGenerated(projectId)));
        onUiThread((VoidResult) () -> assertNotSame("the generated editor reopened without the live model", home,
                live.getResourceSet()));
        onUiThread((VoidResult) () -> page().closeEditor(again, false));
    }

    private interface Opening {
        IEditorPart open() throws PartInitException;
    }

    private static IEditorPart opened(Opening opening) {
        try {
            return opening.open();
        } catch (PartInitException refused) {
            throw new AssertionError("the open was refused: " + refused.getMessage(), refused);
        }
    }

    private static void assertRefused(String failure, Opening opening) {
        String refusal = onUiThread((Result<String>) () -> {
            try {
                IEditorPart opened = opening.open();
                page().closeEditor(opened, false);
                return null;
            } catch (PartInitException refused) {
                return refused.getMessage();
            }
        });
        if (refusal == null) {
            fail(failure);
        }
        assertTrue("the refusal does not say why: " + refusal, refusal.contains("already open in"));
    }

    /** How many operations {@code edit} added to the pending list. */
    private static int pendingGrowth(ProjectSpace space, Runnable edit) {
        return onUiThread((Result<Integer>) () -> {
            int before = space.pendingOperations().size();
            edit.run();
            return space.pendingOperations().size() - before;
        });
    }

    private static void retitle(IEditorPart editor, XMIResource live, String title) {
        EditingDomain domain = domainOf(editor);
        domain.getCommandStack().execute(SetCommand.create(domain, live.getEObject("b1"),
                EXTLibraryPackage.Literals.BOOK__TITLE, title));
    }

    private static EditingDomain domainOf(IEditorPart editor) {
        return ((IEditingDomainProvider) editor).getEditingDomain();
    }

    private static IWorkbenchPage page() {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
    }

    private static IEditorPart openGenerated(String projectId) throws PartInitException {
        return new ModelEditorOpener().open(page(), projectId, MODEL, EXTLibraryPackage.eNS_URI, null);
    }

    private static IEditorPart openReflective(String projectId) throws PartInitException {
        return new ModelEditorOpener().openReflective(page(),
                new ReflectiveModelEditorInput(projectId, MODEL, EXTLibraryPackage.eNS_URI));
    }

    private static void provision(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(EXTLibraryPackage.eINSTANCE)
                .createResource(URI.createURI("borrowed.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName(MODEL);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        Book book = EXTLibraryFactory.eINSTANCE.createBook();
        book.setTitle("b1");
        resource.setID(book, "b1");
        library.getStock().add(book);
        Project project = mapper.toStructuredProject(resource, MODEL, EXTLibraryPackage.eNS_URI);
        onUiThread((VoidResult) () -> workspace.createLocal(projectId, projectId, project));
    }
}
