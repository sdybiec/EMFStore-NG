package com.vellum.workbench.tests;

import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.ui.session.WorkbenchSession;
import com.vellum.workbench.ui.session.WorkspaceProjections;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>A project space opened as a live model is confined to the display thread, and a read from any other thread is
 * caught.</b> The positive control for slice 2's threading audit.
 *
 * <p>The audit runs the whole workbench suite with spaces opened as live models and asks whether any of them was
 * touched off the display thread. "None" means something only if a breach would have been seen. This opens one such
 * space and reads it from a named background thread, deliberately, and asserts the breach was recorded. It runs only
 * when live models are on (the default; off with {@code -Dvellum.structuredSpaces=false}); with them off there is
 * nothing to confine.
 */
public final class ALiveModelIsConfinedToTheDisplayThreadTest extends WorkbenchBotTest {

    @Test
    public void aReadFromAnotherThreadIsRecordedAsABreach() throws Exception {
        Assume.assumeTrue("live models are off", com.vellum.workbench.ui.session.WorkspaceProjections.liveSpaces());
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "confinement-control");
        provision(workspace, projectId);

        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        ProjectSpace space = node.open();
        assertTrue("the space did not open as a live model, so this control controls nothing",
                space.project() instanceof StructuredEmfProject);

        int before = WorkspaceProjections.breaches().size();
        Thread control = new Thread(() -> space.project().contains(ModelElementId.fromString("lib")),
                "confinement-control");
        control.start();
        control.join();

        assertTrue("a read of a live model from another thread was not recorded as a breach",
                WorkspaceProjections.breaches().size() > before);
        assertTrue(WorkspaceProjections.breaches().get(WorkspaceProjections.breaches().size() - 1).getMessage()
                .contains("confinement-control"));
    }

    private static void provision(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("control.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("Confinement control");
        resource.setID(library, "lib");
        resource.getContents().add(library);
        Project project = mapper.toStructuredProject(resource, "Extended Library", EXTLibraryPackage.eNS_URI);
        onUiThread((VoidResult) () -> workspace.createLocal(projectId, projectId, project));
    }
}
