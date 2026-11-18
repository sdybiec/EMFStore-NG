package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Live verification, in the running workbench, that the Model Explorer's Delete actions are gated by node kind
 * (the NodeKindTester + modelNodeSelected/folderNodeSelected fix): a selected <b>model</b> has Delete Model enabled,
 * and a selected <b>folder</b> has Delete Folder enabled. Provisions a local project carrying both a model node
 * ("Extended Library") and a folder node, then reads each context-menu item's live enablement per selection.
 *
 * <p>This covers <b>enablement</b> only. The mismatched action is no longer present-but-greyed on the other kind — the
 * context menu is now scoped by node kind — so its <em>absence</em> is asserted by {@link ContextMenuScopingLiveTest}.
 * Requires a display ({@code xvfb-run}); skipped (not failed) if the workspace is not loaded.
 */
public class DeleteActionEnablementLiveTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String MODEL_NAME = "Extended Library";
    private static final String FOLDER_NAME = "docs";
    private static final String DELETE_MODEL = "Delete Model";
    private static final String DELETE_FOLDER = "Delete Folder";

    @BeforeClass
    public static void showModelingPerspective() {
        bot.perspectiveById("com.vellum.workbench.app.perspective.modeling").activate();
    }

    @Test
    public void deleteActionsAreGatedByNodeKind() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // A local project holding both kinds of structure node: the model (from the mapper) and a folder we add.
        String projectId = uniqueProjectId(workspace, "delete-enablement");
        provisionModelAndFolder(workspace, projectId);

        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        SWTBotTreeItem modelNode = findChild(tree, MODEL_NAME);
        SWTBotTreeItem folderNode = findChild(tree, FOLDER_NAME);
        assertNotNull("the model node appears in the Model Explorer", modelNode);
        assertNotNull("the folder node appears in the Model Explorer", folderNode);

        // Model selected: Delete Model is offered and enabled. (Delete Folder is no longer merely disabled here — it
        // is absent; that is ContextMenuScopingLiveTest's assertion, since the menu is now scoped by node kind.)
        modelNode.select();
        assertTrue("Delete Model is enabled on a model", modelNode.contextMenu(DELETE_MODEL).isEnabled());
        SWTUtils.captureScreenshot("target/screenshots/delete-enablement-model-selected.png");

        // Folder selected: the reverse.
        folderNode.select();
        assertTrue("Delete Folder is enabled on a folder", folderNode.contextMenu(DELETE_FOLDER).isEnabled());
        SWTUtils.captureScreenshot("target/screenshots/delete-enablement-folder-selected.png");
    }

    /** Wait for a child node labelled {@code name} to appear under any project row (expanding re-fetches children). */
    private SWTBotTreeItem findChild(SWTBotTree tree, String name) {
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return locate(tree, name) != null;
            }

            @Override
            public String getFailureMessage() {
                return "the '" + name + "' node never appeared in the Model Explorer tree";
            }
        });
        return locate(tree, name);
    }

    private static SWTBotTreeItem locate(SWTBotTree tree, String name) {
        for (SWTBotTreeItem project : tree.getAllItems()) {
            project.expand();
            for (SWTBotTreeItem child : project.getItems()) {
                if (name.equals(child.getText())) {
                    return child;
                }
            }
        }
        return null;
    }

    private static void provisionModelAndFolder(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("enablement.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("Enablement Library");
        resource.getContents().add(library);

        Project project = mapper.toStructuredProject(resource, MODEL_NAME, EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
        // Add a folder node at the root so the project carries both a MODEL and a FOLDER before the tree first expands.
        var node = workspace.project(projectId).orElseThrow();
        node.open().runOnModelThread(() -> node.directory().createFolder("/", FOLDER_NAME)); // see onItsModelThread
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
