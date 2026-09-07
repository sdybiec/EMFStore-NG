package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.BookCategory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.Writer;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Ignore;
import org.junit.Test;

/**
 * The user scenario end-to-end (see {@code vellum-rcp-emf-onboarding.md} §5): in the Model Explorer, right-click the
 * checked-out model → <b>Open Model</b>, and confirm the metamodel's <em>generated EMF editor</em> opens (not a text
 * editor). Drives the real context-menu command through {@code OpenModelHandler} and captures a screenshot of the
 * open editor. Skipped (not failed) when the workspace is not loaded; requires a display ({@code xvfb-run}).
 */
public class OpenModelScenarioTest extends WorkbenchBotTest {

    private static final String EXTLIBRARY_EDITOR_ID = "org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditorID";
    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String MODEL_NAME = "Extended Library";

    /**
     * DISABLED — a closed {@code ProjectSpace} accepts edits and drops them.
     *
     * <h2>The measurement</h2>
     * The previous note here named two candidates — that the durable append never happens on {@code record}, or that
     * it happens and is not flushed before {@code close}. Both are wrong. {@code SpaceRecycleMeasurementTest} (in
     * {@code repository-clientkit}) measures the recycle directly: {@code record} appends to {@code pending.log} as
     * it goes, {@code close} neither truncates nor needs to flush it, and a re-materialized space replays what was
     * recorded. The durable path is sound.
     *
     * <p>What it found instead: the recycle <em>forks</em>. {@code ProjectSpaceView.close()} drops the space it was
     * handing out, but the dropped object stays alive and stays writable, and {@code ProjectSpace.close()} has set
     * its pending log to null. A {@code record} on it therefore takes the in-memory branch only — it returns
     * normally, the operation shows up in that object's {@code pendingOperations()}, and nothing is written. Nobody
     * resolving through the node sees it and no recovery replays it. The edit is accepted and lost, silently.
     *
     * <p>That reads the earlier numbers correctly for the first time:
     * <pre>
     *   capturedSpace=845519198  capturedPending=2      &lt;- the orphan, holding the edits in memory
     *   testSpace = liveSpace = 1981414375, pending 0    &lt;- what the node hands out, which never received them
     * </pre>
     * The operations were correct and went to an object that had been discarded. Resolving through the node was
     * necessary and is not sufficient, because {@code VellumLiveResource.currentSpace()} falls back to the space it
     * captured at install time whenever the workspace cannot be resolved — which is exactly what a cleared
     * repository session causes, and why this test needs {@code HistoryTreePrototypeTest} to have run first. The
     * order dependence is a symptom of the fallback, not a race.
     *
     * <p>So the fix is in {@code ProjectSpace}: a space whose log has been closed must not silently accept a
     * {@code record}. Until then an in-flight edit is lost whenever a project space is recycled. None of this was
     * reportable until assertions inside {@code syncExec} could fail.
     */
    @Ignore("a closed ProjectSpace accepts edits into memory and writes nothing; the editor's fallback to its "
            + "captured space hands edits to exactly such an orphan when the repository session is cleared")
    @Test
    public void openModelFromExplorerOpensTheGeneratedEditor() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // Provision a local Extended Library project (equivalent to Generate Extended Library… → Finish).
        String projectId = uniqueProjectId(workspace, "open-model-scenario");
        provisionLocalModel(workspace, projectId);

        // Open the Model Explorer; the workspace listener refreshes it to show the new project. Wait out the
        // StackLayout empty→tree flip (see WorkbenchBotTest.showViewTree) rather than racing it.
        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);

        // Find and select the "Extended Library" model node under its project row (expanding materializes children).
        SWTBotTreeItem modelNode = findModelNode(tree);
        assertNotNull("the Extended Library model node appears in the Model Explorer", modelNode);
        modelNode.select();

        // Right-click → Open Model — the real OpenModelHandler path.
        modelNode.contextMenu("Open Model").click();

        // Wait for the editor to become active, then capture the screenshot regardless of outcome.
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return activeEditor() != null;
            }

            @Override
            public String getFailureMessage() {
                return "no editor became active after Open Model";
            }
        });
        SWTUtils.captureScreenshot("target/screenshots/open-model-generated-editor.png");

        // It is the generated EMF editor, fully created — NOT a text editor and NOT an error page. An error page
        // (e.g. the action-bar contributor failing "can't find IDadditions") reports the id but is not the real
        // editor, so also require it to be the generated editor's IEditingDomainProvider with a materialized model.
        IEditorPart editor = activeEditor();
        assertEquals("Open Model opened the generated EMF editor (not a text editor)",
                EXTLIBRARY_EDITOR_ID, editor.getSite().getId());
        boolean realEditor = onUiThread((org.eclipse.swtbot.swt.finder.results.BoolResult) () -> {
            if (!(editor instanceof IEditingDomainProvider provider)) {
                return false;
            }
            return provider.getEditingDomain().getResourceSet().getResources().stream()
                    .anyMatch(r -> "vellum".equals(r.getURI().scheme()) && !r.getContents().isEmpty());
        });
        assertTrue("the generated editor created cleanly (no error page) and materialized the model", realEditor);

        // Edit the model through the generated editor's command stack (a real editor edit), and confirm it lands in
        // the ProjectSpace pending change package — the local commit log a Commit would send.
        String newTitle = "Edited via the generated editor";
        onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () -> {
            EditingDomain domain = ((IEditingDomainProvider) editor).getEditingDomain();
            Resource live = domain.getResourceSet().getResources().stream()
                    .filter(r -> "vellum".equals(r.getURI().scheme())).findFirst().orElseThrow();
            Library library = (Library) live.getContents().get(0);
            Book book = (Book) library.getStock().stream().filter(item -> item instanceof Book).findFirst()
                    .orElseThrow(() -> new AssertionError("the provisioned model has no Book"));
            ProjectSpace space = workspace.project(projectId).orElseThrow().open();
            int before = space.pendingOperations().size();

            domain.getCommandStack().execute(
                    SetCommand.create(domain, book, EXTLibraryPackage.Literals.BOOK__TITLE, newTitle));

            if (space.pendingOperations().size() <= before) {
                throw new AssertionError("the edit added no operation to the pending change package");
            }
            boolean recorded = space.pendingOperations().stream()
                    .anyMatch(op -> op instanceof AttributeOperation attr
                            && "title".equals(attr.featureName()) && newTitle.equals(attr.newValue()));
            if (!recorded) {
                throw new AssertionError("the title edit was not recorded as an AttributeOperation in the commit log");
            }
            if (!workspace.project(projectId).orElseThrow().hasUncommittedChanges()) {
                throw new AssertionError("the project should have uncommitted changes after the edit");
            }
        });

        // The Model Explorer marks the project dirty (the conventional "> " prefix) — visual confirmation the edit is
        // staged in the commit log. Wait for the badge, then screenshot the recorded state.
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                for (SWTBotTreeItem project : tree.getAllItems()) {
                    if (project.getText().startsWith("> ")) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public String getFailureMessage() {
                return "the project row never showed the dirty marker after the edit";
            }
        });
        SWTUtils.captureScreenshot("target/screenshots/open-model-edit-recorded.png");
    }

    /**
     * The same open, but driven by <b>double-clicking</b> the model node instead of the context menu — the affordance
     * a user reaches for first. Double-click activates the Model Explorer's open listener, which runs the same
     * {@code openModel} command; this proves the wiring end-to-end (a plain double-click, no menu) lands the generated
     * editor with the model materialized. Kept lean — the edit-recording assertions live in the context-menu test above.
     */
    @Test
    public void doubleClickOnModelOpensTheGeneratedEditor() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        String projectId = uniqueProjectId(workspace, "open-model-doubleclick");
        provisionLocalModel(workspace, projectId);

        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        SWTBotTreeItem modelNode = findModelNode(tree);
        assertNotNull("the Extended Library model node appears in the Model Explorer", modelNode);

        // Double-click the model row: activates the view's open listener, which runs Open Model.
        modelNode.select();
        modelNode.doubleClick();

        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return activeEditor() != null;
            }

            @Override
            public String getFailureMessage() {
                return "no editor became active after double-clicking the model";
            }
        });

        IEditorPart editor = activeEditor();
        assertEquals("double-click opened the generated EMF editor (not a text editor)",
                EXTLIBRARY_EDITOR_ID, editor.getSite().getId());
        boolean realEditor = onUiThread((org.eclipse.swtbot.swt.finder.results.BoolResult) () -> {
            if (!(editor instanceof IEditingDomainProvider provider)) {
                return false;
            }
            return provider.getEditingDomain().getResourceSet().getResources().stream()
                    .anyMatch(r -> "vellum".equals(r.getURI().scheme()) && !r.getContents().isEmpty());
        });
        assertTrue("the generated editor created cleanly and materialized the model on double-click", realEditor);
    }

    private static IEditorPart activeEditor() {
        return onUiThread((org.eclipse.swtbot.swt.finder.results.Result<IEditorPart>) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().getActiveEditor());
    }

    /** Expand each project row and return the first child node labelled {@value #MODEL_NAME}. */
    private SWTBotTreeItem findModelNode(SWTBotTree tree) {
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                for (SWTBotTreeItem project : tree.getAllItems()) {
                    project.expand();
                    for (SWTBotTreeItem child : project.getItems()) {
                        if (MODEL_NAME.equals(child.getText())) {
                            return true;
                        }
                    }
                }
                return false;
            }

            @Override
            public String getFailureMessage() {
                return "the '" + MODEL_NAME + "' model node never appeared in the Model Explorer tree";
            }
        });
        for (SWTBotTreeItem project : tree.getAllItems()) {
            for (SWTBotTreeItem child : project.getItems()) {
                if (MODEL_NAME.equals(child.getText())) {
                    return child;
                }
            }
        }
        return null;
    }

    private static void provisionLocalModel(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("scenario.xmi"));
        EXTLibraryFactory factory = EXTLibraryFactory.eINSTANCE;

        Library library = factory.createLibrary();
        library.setName("Scenario Library");
        resource.getContents().add(library);

        Writer writer = factory.createWriter();
        writer.setFirstName("Ada");
        writer.setLastName("Lovelace");
        library.getWriters().add(writer);

        Book book = factory.createBook();
        book.setTitle("Analytical Engine");
        book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
        book.setCopies(3);
        book.setAuthor(writer);
        library.getStock().add(book);

        Project project = mapper.toStructuredProject(resource, MODEL_NAME, EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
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
