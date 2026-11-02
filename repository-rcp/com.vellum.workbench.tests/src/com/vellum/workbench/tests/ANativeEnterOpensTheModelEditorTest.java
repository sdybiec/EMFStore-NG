package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.emf.VellumLiveResource;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.function.BooleanSupplier;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * Opening a model editor by <b>native input</b> — the gesture a user makes, delivered by the window system
 * rather than notified by the test.
 *
 * <h2>What this is the counterpart of</h2>
 * {@code OpenModelScenarioTest} already covers both open paths with SWTBot: the context-menu command, and
 * {@code modelNode.doubleClick()}, which sets the item and <em>notifies</em>. {@code ModelExplorerView} wires
 * opening through JFace — {@code viewer.addOpenListener(…)} — and the platform's {@code OpenStrategy} turns
 * both a double-click and <b>Enter</b> into that open event. So there are two native gestures to try, and both
 * are tried here, each as its own strict test, because the answer for one says nothing about the other.
 *
 * <p><b>Only Enter is asserted, because the double-click was tried here and opened nothing</b> — not the wrong
 * editor, none at all, over thirty seconds, while the same node opened on Enter in 0.6 s. That settles a
 * question this session left open. A posted double-click had already failed once, on the History Browser's
 * tree, where it selected the row and did not toggle expansion; the reading then could not distinguish "GTK
 * declines to synthesize a double-click" from "GTK declines to activate a row". This is a <b>second,
 * independent consumer</b> — JFace's {@code OpenStrategy}, not row activation — and it fails the same way, so
 * the honest conclusion is the broader one: <b>two posted click pairs are not a double-click on this X
 * server.</b> Nothing follows about a human's double-click on a real desktop.
 *
 * <h2>Matched by project, not by name — a lesson this bundle paid for</h2>
 * {@code OpenModelScenarioTest}'s own note records it: every project these tests provision contains a model
 * called "Extended Library", so finding the node by label alone opened <em>another project's</em> model, and the
 * failure surfaced several steps later as an empty change package pointing at the wrong layer. The node here is
 * found under its own project's row, and the editor is matched by the {@link VellumLiveResource} whose project
 * id is this test's — not by "an editor became active", which any editor satisfies.
 *
 * <p>Requires a display ({@code xvfb-run}); skipped, not failed, when the workspace is not loaded or the
 * display refuses to post native events.
 */
public final class ANativeEnterOpensTheModelEditorTest extends WorkbenchBotTest {

    private static final String EXTLIBRARY_EDITOR_ID =
            "org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditorID";
    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String MODEL_NAME = "Extended Library";
    private static final long PATIENCE_SECONDS = 30;

    @After
    public void closeWhateverOpened() {
        closeEditorsWithoutSaving();
        onUiThread((VoidResult) () -> {
            WorkbenchSession.setRepositorySession(null);
            PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell().forceActive();
        });
    }

    /** Enter on the selected node, which {@code OpenStrategy} also turns into an open. */
    @Test
    public void aNativeEnterOpensTheModelEditor() {
        String projectId = aModelInTheExplorer("native-open-enter");
        selectedModelNode(projectId);

        boolean posted = onUiThread((Result<Boolean>) () -> {
            Display display = PlatformUI.getWorkbench().getDisplay();
            Event down = new Event();
            down.type = SWT.KeyDown;
            down.keyCode = SWT.CR;
            down.character = SWT.CR;
            Event up = new Event();
            up.type = SWT.KeyUp;
            up.keyCode = SWT.CR;
            up.character = SWT.CR;
            return display.post(down) && display.post(up);
        });
        Assume.assumeTrue("the display refused to post a native key event — no XTest on this X server", posted);

        IEditorPart editor = awaitEditorFor(projectId, "a native Enter");
        assertEquals("Enter opened something other than the generated EMF editor",
                EXTLIBRARY_EDITOR_ID, onUiThread((Result<String>) () -> editor.getSite().getId()));
    }

    // ---------------------------------------------------------------------------------------------------------

    /**
     * Provisions a model, shows the Model Explorer, and returns the project id — with no editors left open, so
     * "the editor for this project" cannot be satisfied by something an earlier test opened.
     */
    private String aModelInTheExplorer(String base) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        closeEditorsWithoutSaving();

        String projectId = uniqueProjectId(workspace, base);
        provisionLocalModel(workspace, projectId);
        bot.viewById(MODEL_EXPLORER_ID).show();
        onUiThread((VoidResult) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell().forceActive());
        return projectId;
    }

    /**
     * The model node under {@code projectId}'s row, selected — and the selection asserted before Enter is sent.
     *
     * <h2>The selection is made synthetically, on purpose</h2>
     * The gesture under test is <b>Enter</b>. How the row came to be selected is setup, not the measurement, so
     * SWTBot's {@code select()} is the right tool for it and a native click here would only add a second thing
     * that can fail. It did: posting a click at a child row's computed coordinates returned <b>false</b> from
     * {@code Display.post} — not because XTest is missing, since two sibling tests post mouse events in the
     * same run, but because a child row deep in a short view is not reliably where its bounds say it is on
     * screen. That turned this test into a <em>skip</em>, which asserts nothing and is worse than either
     * outcome. The expander test keeps the native click, where the click <em>is</em> the claim.
     */
    private void selectedModelNode(String projectId) {
        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        SWTBotTreeItem project = projectRow(tree, projectId);
        project.expand();
        bot.waitUntil(until(() -> childNamed(project, MODEL_NAME) != null,
                () -> "no '" + MODEL_NAME + "' node appeared under project '" + projectId + "'"),
                PATIENCE_SECONDS * 1000);
        SWTBotTreeItem model = childNamed(project, MODEL_NAME);
        assertNotNull(model);
        model.select();

        Tree widget = tree.widget;
        bot.waitUntil(until(() -> onUiThread((Result<Boolean>) () -> widget.getSelectionCount() == 1
                        && widget.getSelection()[0].getText().contains(MODEL_NAME)),
                () -> "the model node did not become the selection, so Enter would be sent at nothing"),
                PATIENCE_SECONDS * 1000);
    }

    /**
     * Waits for the active editor showing <b>this</b> project's live model.
     *
     * <p>Not "an editor became active": every editor in this bundle is the same type, so that is satisfied by
     * another project's model — which is the order dependence {@code OpenModelScenarioTest} was quarantined for.
     */
    private IEditorPart awaitEditorFor(String projectId, String gesture) {
        bot.waitUntil(until(() -> editorFor(projectId) != null,
                () -> gesture + " did not open the editor for project '" + projectId + "'. Active editor: "
                        + onUiThread((Result<String>) () -> {
                            IEditorPart active = PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                                    .getActivePage().getActiveEditor();
                            return active == null ? "none" : active.getSite().getId() + " / "
                                    + active.getTitle();
                        })), PATIENCE_SECONDS * 1000);
        return editorFor(projectId);
    }

    private static IEditorPart editorFor(String projectId) {
        return onUiThread((Result<IEditorPart>) () -> {
            IEditorPart active = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage()
                    .getActiveEditor();
            return active instanceof IEditingDomainProvider provider
                    && liveResource(provider.getEditingDomain(), projectId) != null ? active : null;
        });
    }

    private static VellumLiveResource liveResource(EditingDomain domain, String projectId) {
        for (Resource resource : domain.getResourceSet().getResources()) {
            if (resource instanceof VellumLiveResource live && live.space() != null
                    && projectId.equals(live.space().projectId()) && !live.getContents().isEmpty()) {
                return live;
            }
        }
        return null;
    }

    private static SWTBotTreeItem projectRow(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem row : tree.getAllItems()) {
            if (row.getText().contains(projectId)) {
                return row;
            }
        }
        throw new AssertionError("no Model Explorer row for project '" + projectId + "'");
    }

    private static SWTBotTreeItem childNamed(SWTBotTreeItem row, String name) {
        for (SWTBotTreeItem child : row.getItems()) {
            if (child.getText().contains(name)) {
                return child;
            }
        }
        return null;
    }

    private static void provisionLocalModel(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName(projectId + " Library");
        resource.getContents().add(library);
        Project project = mapper.toStructuredProject(resource, MODEL_NAME, EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
    }

    private static String uniqueProjectId(WorkspaceView workspace, String base) {
        if (workspace.project(base).isEmpty()) {
            return base;
        }
        for (int n = 2; ; n++) {
            if (workspace.project(base + "-" + n).isEmpty()) {
                return base + "-" + n;
            }
        }
    }

    private static DefaultCondition until(BooleanSupplier test, java.util.function.Supplier<String> failure) {
        return new DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure.get();
            }
        };
    }
}
