package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.vellum.workbench.emf.VellumLiveResource;
import com.vellum.workbench.emf.VellumModelUri;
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
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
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
     * Was quarantined, and both earlier quarantine notes blamed the wrong layer.
     *
     * <p>The failure was "the edit added no operation to the pending change package", and it needed another test to
     * have run first. Both diagnoses read that as a project-space defect — first that the editor held a stale space,
     * then that recorded operations did not survive a space being re-materialized — and each was argued from the
     * identity hashes of two {@code ProjectSpace} instances without asking which <em>projects</em> they belonged to.
     * Printing the project ids ended it in one run:
     * <pre>
     *   testProjectId=open-model-scenario   resourceProjectId=history-tree-scenario
     * </pre>
     *
     * <p>The test was editing another project's model. {@link #findModelNode} expanded every project row and
     * returned the first child labelled {@value #MODEL_NAME}, and every project these tests provision contains a
     * model with exactly that name — so as soon as any earlier test had provisioned one, this test opened, edited
     * and asserted against a model that was not its own. That is the whole of the order dependence. The operations
     * were recorded correctly, completely, and durably, into the project whose model was actually on screen; the
     * pending change package this test then examined was a different project's, and empty for good reason.
     *
     * <p>The row is now matched by project, and {@link #awaitActiveEditorFor} waits for the editor showing
     * <em>this</em> project rather than any editor — which is what the test always meant, and what turns a wrong
     * editor from a silent pass into a legible failure.
     */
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
        SWTBotTreeItem modelNode = findModelNode(tree, projectId);
        assertNotNull("the Extended Library model node appears in the Model Explorer", modelNode);
        modelNode.select();

        // Right-click → Open Model — the real OpenModelHandler path.
        modelNode.contextMenu("Open Model").click();

        // Wait for the editor showing THIS project to become active, then capture the screenshot regardless.
        IEditorPart editor = awaitActiveEditorFor(projectId);
        SWTUtils.captureScreenshot("target/screenshots/open-model-generated-editor.png");

        // It is the generated EMF editor, fully created — NOT a text editor and NOT an error page. An error page
        // (e.g. the action-bar contributor failing "can't find IDadditions") reports the id but is not the real
        // editor; awaitActiveEditorFor already required a materialized live model, which an error page has not got.
        assertEquals("Open Model opened the generated EMF editor (not a text editor)",
                EXTLIBRARY_EDITOR_ID, editor.getSite().getId());

        // Edit the model through the generated editor's command stack (a real editor edit), and confirm it lands in
        // the ProjectSpace pending change package — the local commit log a Commit would send.
        String newTitle = "Edited via the generated editor";
        onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () -> {
            EditingDomain domain = ((IEditingDomainProvider) editor).getEditingDomain();
            Resource live = liveResourceOf(domain, projectId);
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
        SWTBotTreeItem modelNode = findModelNode(tree, projectId);
        assertNotNull("the Extended Library model node appears in the Model Explorer", modelNode);

        // Double-click the model row: activates the view's open listener, which runs Open Model.
        modelNode.select();
        modelNode.doubleClick();

        IEditorPart editor = awaitActiveEditorFor(projectId);
        assertEquals("double-click opened the generated EMF editor (not a text editor)",
                EXTLIBRARY_EDITOR_ID, editor.getSite().getId());
    }

    /**
     * Waits until the <em>active</em> editor is the one showing {@code projectId}'s live model, and returns it.
     *
     * <h2>Why "an editor became active" was not good enough</h2>
     * It used to wait for {@code activeEditor() != null} and assert on whatever that was — which is satisfied by any
     * editor, including one showing a different project's model. Every editor here is the same editor <em>type</em>,
     * so the editor-id assertion below passed on the wrong one too, and the first thing that noticed was an empty
     * pending change package several steps later, pointing at the wrong layer. Waiting for the editor showing the
     * project this test provisioned is both what the test meant and what makes the wrong editor say so.
     *
     * <p>A model is identified by the project id in its {@code vellum:} URI, which a copy ({@link VellumLiveResource})
     * and a lent live model (slice 4) both carry, with a materialized model required —
     * which also rules out an error page (no live resource, so never a match), the check the old code made
     * separately.
     */
    private IEditorPart awaitActiveEditorFor(String projectId) {
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return activeEditorFor(projectId) != null;
            }

            @Override
            public String getFailureMessage() {
                return "no editor for project '" + projectId + "' became active; "
                        + onUiThread((org.eclipse.swtbot.swt.finder.results.Result<String>) () -> {
                            IEditorPart active = activeEditor();
                            StringBuilder open = new StringBuilder();
                            for (org.eclipse.ui.IWorkbenchWindow window
                                    : PlatformUI.getWorkbench().getWorkbenchWindows()) {
                                for (org.eclipse.ui.IWorkbenchPage page : window.getPages()) {
                                    for (org.eclipse.ui.IEditorReference ref : page.getEditorReferences()) {
                                        IEditorPart part = ref.getEditor(false);
                                        open.append(open.length() == 0 ? "" : ", ").append(ref.getTitle())
                                                .append(" [").append(part == null ? "not restored"
                                                        : describe(part)).append("]");
                                    }
                                }
                            }
                            return "active=" + (active == null ? "none" : describe(active))
                                    + "; open editors: " + (open.length() == 0 ? "none" : open);
                        });
            }
        });
        return activeEditorFor(projectId);
    }

    /** The active editor if it shows {@code projectId}'s live model, else null. */
    private static IEditorPart activeEditorFor(String projectId) {
        return onUiThread((org.eclipse.swtbot.swt.finder.results.Result<IEditorPart>) () -> {
            IEditorPart active = activeEditor();
            return active instanceof IEditingDomainProvider provider
                    && liveResource(provider.getEditingDomain(), projectId) != null ? active : null;
        });
    }

    /** The editor's live resource for {@code projectId}, materialized — or null when it is showing something else. */
    private static Resource liveResource(EditingDomain domain, String projectId) {
        for (Resource resource : domain.getResourceSet().getResources()) {
            // By its vellum: URI, so a lent live model (slice 4) is recognised as well as a copy (VellumLiveResource).
            if (VellumModelUri.SCHEME.equals(resource.getURI().scheme())
                    && projectId.equals(VellumModelUri.parse(resource.getURI()).projectId())
                    && !resource.getContents().isEmpty()) {
                return resource;
            }
        }
        return null;
    }

    /** As {@link #liveResource}, but for a caller that has already established the editor is the right one. */
    private static Resource liveResourceOf(EditingDomain domain, String projectId) {
        Resource live = liveResource(domain, projectId);
        if (live == null) {
            throw new AssertionError("the editor no longer shows project '" + projectId + "'");
        }
        return live;
    }

    /** Which project an editor is showing, for a failure message. Must run on the UI thread. */
    private static String describe(IEditorPart editor) {
        if (!(editor instanceof IEditingDomainProvider provider)) {
            return "not a model editor";
        }
        for (Resource resource : provider.getEditingDomain().getResourceSet().getResources()) {
            if (VellumModelUri.SCHEME.equals(resource.getURI().scheme())) {
                return "project " + VellumModelUri.parse(resource.getURI()).projectId();
            }
        }
        return "no live model";
    }

    private static IEditorPart activeEditor() {
        return onUiThread((org.eclipse.swtbot.swt.finder.results.Result<IEditorPart>) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().getActiveEditor());
    }

    /**
     * The {@value #MODEL_NAME} node under <b>{@code projectId}'s</b> project row.
     *
     * <h2>Why the project row has to be named</h2>
     * This used to expand every project row and return the first child labelled {@value #MODEL_NAME}. Every project
     * these tests provision holds a model with that same name, so once the workbench had more than one — which is to
     * say once any earlier test had provisioned one, hence the order dependence — "the first" was somebody else's.
     * The test then opened that model, edited it, and looked for the operations in its own project's change package,
     * where they had no reason to be. Two rounds of diagnosis blamed the project-space layer for the mismatch it
     * found; the mismatch was here, in the row this method picked.
     *
     * <p>Rows are matched on the project's local name, tolerating the Model Explorer's "&gt; " dirty prefix.
     */
    private SWTBotTreeItem findModelNode(SWTBotTree tree, String projectId) {
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return modelNodeIn(tree, projectId) != null;
            }

            @Override
            public String getFailureMessage() {
                StringBuilder rows = new StringBuilder();
                for (SWTBotTreeItem project : tree.getAllItems()) {
                    rows.append(rows.length() == 0 ? "" : ", ").append(project.getText());
                }
                return "no '" + MODEL_NAME + "' node appeared under project '" + projectId
                        + "' in the Model Explorer; project rows were: " + rows;
            }
        });
        return modelNodeIn(tree, projectId);
    }

    /** The model node under {@code projectId}'s row, expanding rows as it goes, or null while it is not there yet. */
    private static SWTBotTreeItem modelNodeIn(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem project : tree.getAllItems()) {
            if (!isRowFor(project, projectId)) {
                continue;
            }
            project.expand();
            for (SWTBotTreeItem child : project.getItems()) {
                if (MODEL_NAME.equals(child.getText())) {
                    return child;
                }
            }
        }
        return null;
    }

    /**
     * Whether a project row is {@code projectId}'s.
     *
     * <p>A row reads {@code "> open-model-scenario [SHARED]  ⟳ Modified"} at its most decorated: a "&gt; " prefix
     * when there are uncommitted changes, then the local name, then state and sync decorations. So the name is
     * matched at a word boundary rather than against the whole label — and at a boundary rather than as a prefix,
     * because {@code open-model-scenario} is a prefix of {@code open-model-scenario-2}, which
     * {@link #uniqueProjectId} will happily mint.
     */
    private static boolean isRowFor(SWTBotTreeItem project, String projectId) {
        String label = project.getText();
        String name = label.startsWith("> ") ? label.substring(2) : label;
        return name.equals(projectId) || name.startsWith(projectId + " ");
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
