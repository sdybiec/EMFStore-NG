package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.ui.CollaboratorsView;
import com.vellum.workbench.ui.ModelExplorerView;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.services.Collaborators;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * <b>The Collaborators view lists who else is in each server project and where, and shows a person's place in the
 * Model Explorer.</b> Where each person is, in words, is {@code CollaboratorsTest}'s; this is the view: its rows, what
 * it says when it has none, its place in the Modeling perspective, and the reveal it ends in.
 */
public class CollaboratorsViewTest extends WorkbenchBotTest {

    @BeforeClass
    public static void showModelingPerspective() {
        bot.perspectiveById("com.vellum.workbench.app.perspective.modeling").activate();
    }

    private static CollaboratorsView view() {
        AtomicReference<CollaboratorsView> view = new AtomicReference<>();
        Display.getDefault().syncExec(() -> {
            try {
                view.set((CollaboratorsView) PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage()
                        .showView(CollaboratorsView.ID));
            } catch (Exception failed) {
                throw new IllegalStateException(failed);
            }
        });
        return view.get();
    }

    /** A fresh Modeling perspective has it, under the Model Explorer it reveals into. */
    @Test
    public void theModelingPerspectiveShowsIt() {
        AtomicReference<String> views = new AtomicReference<>();
        AtomicReference<Object> found = new AtomicReference<>();
        Display.getDefault().syncExec(() -> {
            org.eclipse.ui.IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            page.resetPerspective();
            found.set(page.findViewReference(CollaboratorsView.ID));
            views.set(java.util.Arrays.stream(page.getViewReferences())
                    .map(org.eclipse.ui.IViewReference::getId).toList().toString());
        });
        assertNotNull("the Collaborators view is not in the Modeling perspective: " + views.get(), found.get());
    }

    @Test
    public void itListsEachProjectsPeopleAndWhereTheyAre() {
        CollaboratorsView view = view();
        Display.getDefault().syncExec(() -> view.show(List.of(new Collaborators.InProject("p1", "Gutenberg",
                List.of(new Collaborators.Person("alice", "Book Dune in Shelf/Library", null, Instant.now()),
                        new Collaborators.Person("bob", "in the project", null, Instant.now())))), false));

        SWTBotTree tree = bot.viewById(CollaboratorsView.ID).bot().tree();
        SWTBotTreeItem project = tree.getTreeItem("Gutenberg  (2 others)");
        assertEquals(List.of("alice  —  Book Dune in Shelf/Library", "bob  —  in the project"),
                project.getNodes());
        assertEquals("", contentDescription(view));
    }

    /**
     * The view redraws from {@code PresenceService} after each of its refreshes, so it never disagrees with the
     * decorations. Rows drawn by hand are replaced by the service's, which has nobody in this test runtime.
     */
    @Test
    public void itRedrawsWhenPresenceRefreshes() {
        CollaboratorsView view = view();
        Display.getDefault().syncExec(() -> view.show(List.of(new Collaborators.InProject("p1", "Stale",
                List.of(new Collaborators.Person("ghost", "in the project", null, Instant.now())))), false));
        assertEquals(1, bot.viewById(CollaboratorsView.ID).bot().tree().rowCount());

        com.vellum.workbench.ui.services.PresenceService service =
                com.vellum.workbench.ui.services.PresenceService.get();
        com.humanfactor.emf.repository.model.ContainmentPolicy current = service.containment();
        service.useContainment(() -> current); // the same policy: a refresh that changes nothing else

        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return WorkbenchBotTest.bot.viewById(CollaboratorsView.ID).bot().tree().rowCount() == 0;
            }

            @Override
            public String getFailureMessage() {
                return "the view still shows rows nobody announced: it did not redraw on the presence refresh";
            }
        });
    }

    /** Nobody here, and no presence on this server, used to look the same. */
    @Test
    public void anEmptyListSaysWhy() {
        CollaboratorsView view = view();
        Display.getDefault().syncExec(() -> view.show(List.of(), false));
        assertEquals("Nobody else is in your server projects right now.", contentDescription(view));
        Display.getDefault().syncExec(() -> view.show(List.of(), true));
        assertEquals("This server does not offer presence, so nobody can be shown here.", contentDescription(view));
    }

    /** Double-clicking a person selects their place in the Model Explorer, expanding the folders above it. */
    @Test
    public void doubleClickingAPersonRevealsTheirPlace() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = uniqueProjectId(workspace, "collaborators-reveal");
        ModelElementId inner = provisionNestedFolders(workspace, projectId);

        CollaboratorsView view = view();
        Display.getDefault().syncExec(() -> view.show(List.of(new Collaborators.InProject(projectId, projectId,
                List.of(new Collaborators.Person("alice", "at Shelf/Inner", inner, Instant.now())))), false));
        bot.viewById(CollaboratorsView.ID).bot().tree().getTreeItem(projectId + "  (1 other)")
                .getNode("alice  —  at Shelf/Inner").doubleClick();

        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                Object selected = explorerSelection();
                return selected instanceof StructuredEntry entry && entry.node().id().equals(inner);
            }

            @Override
            public String getFailureMessage() {
                return "the Model Explorer never selected Shelf/Inner; it selected " + explorerSelection();
            }
        });
    }

    private static Object explorerSelection() {
        AtomicReference<Object> selected = new AtomicReference<>();
        Display.getDefault().syncExec(() -> {
            ModelExplorerView explorer = (ModelExplorerView) PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                    .getActivePage().findView(ModelExplorerView.ID);
            selected.set(explorer == null ? null : ((IStructuredSelection) explorer.getSite().getSelectionProvider()
                    .getSelection()).getFirstElement());
        });
        return selected.get();
    }

    private static String contentDescription(CollaboratorsView view) {
        AtomicReference<String> text = new AtomicReference<>();
        Display.getDefault().syncExec(() -> text.set(view.getContentDescription()));
        return text.get();
    }

    /** A local project with a model at its root and the folders {@code Shelf/Inner}; returns {@code Inner}'s id. */
    private static ModelElementId provisionNestedFolders(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("collaborators.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("Reveal Library");
        resource.getContents().add(library);
        Project project = mapper.toStructuredProject(resource, "Reveal Library", EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        AtomicReference<ModelElementId> inner = new AtomicReference<>();
        node.open().runOnModelThread(() -> {
            node.directory().createFolder("/", "Shelf");
            inner.set(node.directory().createFolder("/Shelf", "Inner"));
        });
        assertTrue(inner.get() != null);
        return inner.get();
    }

    private static String uniqueProjectId(WorkspaceView workspace, String base) {
        if (workspace.project(base).isEmpty()) {
            return base;
        }
        for (int n = 2; ; n++) {
            String candidate = base + "-" + n;
            if (workspace.project(candidate).isEmpty()) {
                return candidate;
            }
        }
    }
}
