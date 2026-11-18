package com.vellum.workbench.tests;

import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.xmi.XMIResource;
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
 * <b>Removing a project from the workspace closes the editors showing it</b>, of either kind, in either mode.
 *
 * <p>Remove from Workspace closes the project's space, deliberately: a closed space refuses an edit rather than record
 * it into a fork nobody reads ({@code WorkspaceView#dropNodes}). Nothing closed the editors, though. An editor left open
 * on a removed project showed a model that no longer belonged to anything, and its next edit was refused by a recorder
 * whose failure, unless it is a stale edit, goes only to the log. With live models the editor shows the space's own
 * objects, so the edit is in the model before the recorder is refused, which makes the editor's display wrong as well
 * as unrecorded. Either way the user saw an editable model and lost what they did in it. Closing the editors with the
 * project is what the removal meant.
 */
public final class RemovingAProjectClosesItsEditorsTest extends WorkbenchBotTest {

    private static final String MODEL = "Removed Library";

    @Test
    public void removingAProjectClosesItsReflectiveEditor() {
        removingTheProjectClosesItsEditor(false);
    }

    @Test
    public void removingAProjectClosesItsGeneratedEditor() {
        removingTheProjectClosesItsEditor(true);
    }

    private void removingTheProjectClosesItsEditor(boolean generated) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace,
                generated ? "removed-generated" : "removed-reflective");
        provision(workspace, projectId);

        IEditorPart editor = onUiThread((Result<IEditorPart>) () -> open(projectId, generated));
        assertTrue("the ground: the editor is open", onUiThread((Result<Boolean>) () -> isOpen(editor)));

        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> workspace.remove(node)); // what Remove from Workspace does

        bot.waitUntil(until(() -> !onUiThread((Result<Boolean>) () -> isOpen(editor)),
                "the " + (generated ? "generated" : "reflective") + " editor of a removed project is still open, "
                        + "showing a model that belongs to nothing and refusing every edit into the log"));
    }

    private static org.eclipse.swtbot.swt.finder.waits.DefaultCondition until(
            java.util.function.BooleanSupplier test, String failure) {
        return new org.eclipse.swtbot.swt.finder.waits.DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure;
            }
        };
    }

    private static boolean isOpen(IEditorPart editor) {
        return page().findEditor(editor.getEditorInput()) == editor;
    }

    private static IWorkbenchPage page() {
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
    }

    private static IEditorPart open(String projectId, boolean generated) {
        try {
            return generated
                    ? new ModelEditorOpener().open(page(), projectId, MODEL, EXTLibraryPackage.eNS_URI, null)
                    : new ModelEditorOpener().openReflective(page(),
                            new ReflectiveModelEditorInput(projectId, MODEL, EXTLibraryPackage.eNS_URI));
        } catch (PartInitException refused) {
            throw new AssertionError("the editor did not open: " + refused.getMessage(), refused);
        }
    }

    private static void provision(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(EXTLibraryPackage.eINSTANCE)
                .createResource(URI.createURI("removed.xmi"));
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
