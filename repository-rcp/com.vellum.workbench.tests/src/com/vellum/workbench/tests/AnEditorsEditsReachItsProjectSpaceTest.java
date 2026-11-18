package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.MoveCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.Writer;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>An edit made in the model editor reaches the project space it was recorded into</b>, so the space's project
 * stays "base plus pending", and anything rebuilt from it shows the edit.
 *
 * <h2>The defect this pins</h2>
 * Reported from Windows: a user reordered the Gutenberg Library's writers by drag-and-drop, committed, and a second
 * workbench's fresh checkout showed the reorder, while the <em>author's</em> editor showed the original order,
 * both at the same version. The server was right and the author was wrong.
 *
 * <p>The editor works on a <em>copy</em>: {@code VellumLiveResource} materializes the space's project into EMF and
 * records each edit with {@code ProjectSpace.record}, which appends to the pending list and, by its own contract,
 * expects the caller to have applied the operation to the space's project already. That contract is what
 * {@code EmfModelMapper.addEmptyModel} does, apply then record. The editor's recorder only recorded. So the pending
 * list, and therefore the commit, carried the edit, and the space's project never did. A commit then advanced the
 * space to the new version with its project still holding the old content, and anything rebuilt from that project,
 * such as a reopened editor, showed the edit undone.
 *
 * <p>Two kinds of edit, a move and an attribute set, because the defect is not about moves: the reorder was simply
 * the edit that made it visible. The reopen is the user's symptom, without needing a server or a commit.
 */
public final class AnEditorsEditsReachItsProjectSpaceTest extends WorkbenchBotTest {

    private static final String MODEL = "Extended Library";

    @Test
    public void aMoveAndASetInTheEditorReachTheSpaceAndSurviveAReopen() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "editor-edits-reach-space");
        provisionWriters(workspace, projectId, 5);

        List<String> edited = onUiThread((Result<List<String>>) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            IEditorPart editor = open(page, projectId);
            try {
                EditingDomain domain = ((IEditingDomainProvider) editor).getEditingDomain();
                CommandStack stack = domain.getCommandStack();
                Library library = library(domain);
                Writer last = library.getWriters().get(4);
                stack.execute(MoveCommand.create(domain, library, EXTLibraryPackage.Literals.LIBRARY__WRITERS, last, 0));
                stack.execute(SetCommand.create(domain, library.getWriters().get(1),
                        EXTLibraryPackage.Literals.PERSON__FIRST_NAME, "Renamed"));
                return describe(library);
            } finally {
                page.closeEditor(editor, false);
            }
        });
        assertEquals("the edits did not take effect in the editor itself, so this test proves nothing",
                List.of("w5:Writer5", "w1:Renamed", "w2:Writer2", "w3:Writer3", "w4:Writer4"), edited);

        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        assertEquals("the editor showed these edits, and the pending list carries them, but the project space's own "
                        + "project does not. A commit would advance the space with this content, and a rebuilt "
                        + "editor would show the edits undone",
                edited, onItsModelThread(space, AnEditorsEditsReachItsProjectSpaceTest::describe));

        List<String> reopened = onUiThread((Result<List<String>>) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            IEditorPart editor = open(page, projectId);
            try {
                return describe(library(((IEditingDomainProvider) editor).getEditingDomain()));
            } finally {
                page.closeEditor(editor, false);
            }
        });
        assertEquals("a reopened editor must show the edits it was closed with", edited, reopened);
    }

    // ---------------------------------------------------------------------------------------------------------

    private static IEditorPart open(IWorkbenchPage page, String projectId) {
        try {
            return new ModelEditorOpener().open(page, projectId, MODEL, EXTLibraryPackage.eNS_URI, null);
        } catch (Exception opening) {
            throw new AssertionError("opening the model failed: " + opening.getMessage(), opening);
        }
    }

    private static Library library(EditingDomain domain) {
        Resource live = domain.getResourceSet().getResources().stream()
                .filter(r -> "vellum".equals(r.getURI().scheme()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no vellum: resource in the editor"));
        return (Library) live.getContents().get(0);
    }

    /** {@code id:firstName} for each writer, in list order, read from the editor's EMF model. */
    private static List<String> describe(Library library) {
        List<String> out = new ArrayList<>();
        for (Writer writer : library.getWriters()) {
            out.add(((XMIResource) writer.eResource()).getID(writer) + ":" + writer.getFirstName());
        }
        return out;
    }

    /**
     * The same, read from the project space's project by materializing it exactly as a rebuilt editor does.
     *
     * <p>Not by reading {@code references("writers")}: in EXTLibrary, {@code Library.writers} is a member of the
     * {@code people} feature map, so the project stores it in {@code featureMap("people")} and the library element
     * carries no {@code writers} reference at all. The first version of this test read the reference and saw an empty
     * list before any edit, which was the representation, not the defect. Materializing compares like with like.
     */
    private static List<String> describe(Project project) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource rebuilt = mapper.toResource(EmfModelMapper.domainOnly(project), EXTLibraryPackage.eINSTANCE,
                resourceSet, URI.createURI("rebuilt.xmi"));
        return describe((Library) rebuilt.getContents().get(0));
    }

    private static void provisionWriters(WorkspaceView workspace, String projectId, int count) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("writers.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("Writers Library");
        resource.setID(library, "lib");
        resource.getContents().add(library);
        for (int i = 1; i <= count; i++) {
            Writer writer = EXTLibraryFactory.eINSTANCE.createWriter();
            writer.setFirstName("Writer" + i);
            resource.setID(writer, "w" + i);
            library.getWriters().add(writer);
        }
        Project project = mapper.toStructuredProject(resource, MODEL, EXTLibraryPackage.eNS_URI);
        onUiThread((VoidResult) () -> workspace.createLocal(projectId, projectId, project));
    }
}
