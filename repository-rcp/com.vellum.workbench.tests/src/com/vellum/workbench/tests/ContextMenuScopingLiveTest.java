package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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
import org.eclipse.swtbot.swt.finder.exceptions.WidgetNotFoundException;
import org.eclipse.swtbot.swt.finder.utils.SWTBotPreferences;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Live verification that the Model Explorer's context menu is <b>scoped to the selected node kind</b>: it offers only
 * the actions that could apply to what is selected, rather than one flat menu of everything with most entries greyed
 * out. Provisions a local project carrying both a model node and a folder node, then reads the live menu for each of
 * the three selections (project / folder / model).
 *
 * <p><b>The rule being pinned.</b> Every contribution to
 * {@code popup:com.vellum.workbench.ui.modelExplorer} carries a {@code visibleWhen} naming the node kinds it applies
 * to. Visibility answers "could this ever apply to this object?" and is decided by <em>structure</em> alone;
 * {@code enabledWhen} still answers "is it possible right now?" and keeps the transient conditions (notably
 * {@code isConnected}). That split is deliberate: an action hidden because you are offline would make the menu change
 * shape as the connection flaps, which is worse than a greyed-out item — so Commit stays visible-but-disabled on a
 * disconnected project, while Delete Folder is simply absent from a model.
 *
 * <p>Requires a display ({@code xvfb-run}); skipped (not failed) if the workspace is not loaded.
 */
public class ContextMenuScopingLiveTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String MODEL_NAME = "Extended Library";
    private static final String FOLDER_NAME = "docs";

    @BeforeClass
    public static void showModelingPerspective() {
        bot.perspectiveById("com.vellum.workbench.app.perspective.modeling").activate();
    }

    @Test
    public void contextMenuOffersOnlyWhatAppliesToTheSelectedNodeKind() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        String projectId = uniqueProjectId(workspace, "context-menu-scoping");
        provisionModelAndFolder(workspace, projectId);

        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        SWTBotTreeItem projectNode = findProject(tree, projectId);
        SWTBotTreeItem modelNode = findChild(tree, MODEL_NAME);
        SWTBotTreeItem folderNode = findChild(tree, FOLDER_NAME);
        assertNotNull("the project node appears in the Model Explorer", projectNode);
        assertNotNull("the model node appears in the Model Explorer", modelNode);
        assertNotNull("the folder node appears in the Model Explorer", folderNode);

        // --- a PROJECT: whole-project actions, none of the per-node ones -------------------------------------------
        projectNode.select();
        assertHasItems(projectNode, "project",
                "Share…", "Commit…", "Update…", "Show History", "Revert Local Changes…", "Remove from Workspace",
                "Rename Project…", "New Folder…", "Export Model…");
        assertNoItems(projectNode, "project",
                "Delete Model", "Delete Folder", "Open Model", "Rename", "Move…",
                "Open Attachment", "Replace Attachment", "Remove Attachment", "Show Element History");

        // Visibility is structural, not transient: with no server session Commit is present but disabled.
        assertTrue("Commit is offered on a project", projectNode.contextMenu("Commit…") != null);
        SWTUtils.captureScreenshot("target/screenshots/context-menu-project.png");

        // --- a FOLDER: container + per-node actions, no model or project ones --------------------------------------
        folderNode.select();
        assertHasItems(folderNode, "folder", "Delete Folder", "Rename", "Move…", "New Folder…", "Attach File…");
        assertNoItems(folderNode, "folder",
                "Delete Model", "Open Model", "Share…", "Commit…", "Remove from Workspace", "Rename Project…",
                "Open Attachment", "Show Element History");
        SWTUtils.captureScreenshot("target/screenshots/context-menu-folder.png");

        // --- a MODEL: model actions, and neither the folder nor the project ones -----------------------------------
        modelNode.select();
        assertHasItems(modelNode, "model", "Delete Model", "Open Model", "Rename", "Move…", "Show Element History");
        assertNoItems(modelNode, "model",
                "Delete Folder", "New Folder…", "Attach File…", "Share…", "Commit…", "Remove from Workspace",
                "Open Attachment");
        SWTUtils.captureScreenshot("target/screenshots/context-menu-model.png");
    }

    /** Every label must be present on the node's menu (enabled or not — this asserts visibility). */
    private static void assertHasItems(SWTBotTreeItem node, String kind, String... labels) {
        for (String label : labels) {
            try {
                node.contextMenu(label);
            } catch (WidgetNotFoundException absent) {
                fail("'" + label + "' should be offered on a " + kind + " node, but the context menu does not carry it");
            }
        }
    }

    /**
     * No label may appear on the node's menu — the point of the change: not shown rather than shown-and-greyed.
     *
     * <p>Each miss costs a full {@code SWTBotPreferences.TIMEOUT} while SWTBot retries the lookup, and this class
     * asserts ~24 of them, so the default 5s would put two minutes on every build. The timeout is dropped for the
     * duration and restored in a {@code finally}. Safe here because the menu is already materialized — the
     * {@link #assertHasItems} call for this same node ran first, at the normal timeout — so a short wait cannot race
     * a menu that is still being built.
     */
    private static void assertNoItems(SWTBotTreeItem node, String kind, String... labels) {
        long previous = SWTBotPreferences.TIMEOUT;
        SWTBotPreferences.TIMEOUT = 250;
        try {
            for (String label : labels) {
                try {
                    node.contextMenu(label);
                } catch (WidgetNotFoundException expected) {
                    continue; // the expected outcome
                }
                fail("'" + label + "' cannot apply to a " + kind + " node, so it must not appear on its context menu "
                        + "(check its visibleWhen in the modelExplorer popup contribution)");
            }
        } finally {
            SWTBotPreferences.TIMEOUT = previous;
        }
    }

    private SWTBotTreeItem findProject(SWTBotTree tree, String projectId) {
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return locateProject(tree, projectId) != null;
            }

            @Override
            public String getFailureMessage() {
                return "the '" + projectId + "' project never appeared in the Model Explorer tree";
            }
        });
        return locateProject(tree, projectId);
    }

    private static SWTBotTreeItem locateProject(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem project : tree.getAllItems()) {
            if (project.getText().contains(projectId)) {
                return project;
            }
        }
        return null;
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
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("scoping.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("Scoping Library");
        resource.getContents().add(library);

        Project project = mapper.toStructuredProject(resource, MODEL_NAME, EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
        // Both structure kinds present before the tree first expands: a MODEL from the mapper and a FOLDER we add.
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
