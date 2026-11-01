package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.ui.actions.RemoteRoles;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SavedServer;
import com.vellum.workbench.ui.session.SavedServerRegistry;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.function.BooleanSupplier;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTable;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * The P4 Permissions entry point: a <b>Permissions…</b> command on the Model Repositories view scopes the existing M8
 * {@link com.vellum.workbench.ui.PermissionsView} to the selected <b>remote</b> project, on that project's owning
 * server session — reusing the ACL view rather than a second admin surface. Shares a project (so the caller is its
 * ADMIN), selects its remote row, runs the command, and checks the Permissions view lists the admin grant. Requires a
 * display ({@code xvfb-run}).
 */
public class RemotePermissionsLiveTest extends WorkbenchBotTest {

    private static final String REPOSITORIES_VIEW_ID = "com.vellum.workbench.ui.modelRepositories";
    private static final String PERMISSIONS_VIEW_ID = "com.vellum.workbench.ui.permissions";
    private static final String MODEL_NAME = "Extended Library";

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        onUiThread((VoidResult) () -> {
            WorkbenchSession.setRepositorySession(null);
            if (server != null) {
                SavedServerRegistry.remove("localhost", server.port());
            }
            org.eclipse.ui.IWorkbenchWindow window = org.eclipse.ui.PlatformUI.getWorkbench()
                    .getActiveWorkbenchWindow();
            if (window != null) {
                window.getShell().forceActive();
            }
        });
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void permissionsCommandScopesTheViewToTheSelectedRemoteProject() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // 1. Boot a server, connect, and share a project — sharing makes alice the project's ADMIN.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(new RepositoryService(new InMemoryPersistenceProvider()), sessions,
                        new AclAuthorizationStrategy()), sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        assertNotNull(session);

        String projectId = uniqueProjectId(workspace, "permissions-scenario");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> {
            ShareActions.shareLocal(session, workspace, node, projectId, "Initial share");
            SavedServerRegistry.upsert(new SavedServer("localhost", server.port(), false, "alice"));
            WorkbenchSession.addRepositorySession(session);
        });

        // 2. Select the project's remote row in the Model Repositories view and wait for its ADMIN role to resolve
        //    (the Permissions command is admin-gated).
        SWTBotView repositories = bot.viewById(REPOSITORIES_VIEW_ID);
        repositories.show();
        SWTBotTree tree = showViewTree("com.vellum.workbench.ui.modelRepositories");
        bot.waitUntil(condition(() -> tree.getAllItems().length >= 1,
                "the server root did not appear"));
        // The root appears from the saved-server registry; its projects are listed in the background
        // (ViewRefresh), so wait for the row to exist before selecting it rather than asserting it already does.
        String rootLabel = "localhost:" + server.port();
        bot.waitUntil(condition(() -> hasChild(tree, rootLabel, projectId),
                "the shared project's row did not appear under " + rootLabel));
        selectChild(tree, rootLabel, projectId);
        bot.waitUntil(condition(() -> {
            Role role = RemoteRoles.of(projectId);
            return role != null && role.satisfies(Role.ADMIN);
        }, "the caller's ADMIN role for the shared project did not resolve"));

        // 3. Run Permissions… — the M8 Permissions view opens, scoped to this remote project, listing the admin grant.
        repositories.setFocus();
        onUiThread((VoidResult) () -> executeCommand("com.vellum.workbench.ui.remotePermissions"));

        SWTBotView permissions = bot.viewById(PERMISSIONS_VIEW_ID);
        permissions.show();
        SWTBotTable grants = permissions.bot().table();
        bot.waitUntil(condition(() -> hasUser(grants, "alice"),
                "the Permissions view did not list the admin grant for the shared project"));
        assertTrue("the Permissions view lists alice's grant", hasUser(grants, "alice"));
        SWTUtils.captureScreenshot("target/screenshots/model-repositories-permissions.png");
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static boolean hasUser(SWTBotTable table, String user) {
        for (int r = 0; r < table.rowCount(); r++) {
            if (user.equals(table.cell(r, 0))) {
                return true;
            }
        }
        return false;
    }

    private static void selectChild(SWTBotTree tree, String rootLabel, String childId) {
        for (SWTBotTreeItem root : tree.getAllItems()) {
            if (root.getText().contains(rootLabel)) {
                root.expand();
                for (SWTBotTreeItem child : root.getItems()) {
                    if (child.getText().contains(childId)) {
                        child.select();
                        return;
                    }
                }
            }
        }
        throw new AssertionError("no child " + childId + " under " + rootLabel);
    }

    /** Whether {@code childId}'s row is present under {@code rootLabel} — the selectable form of the wait above. */
    private static boolean hasChild(SWTBotTree tree, String rootLabel, String childId) {
        for (SWTBotTreeItem root : tree.getAllItems()) {
            if (root.getText().contains(rootLabel)) {
                root.expand();
                for (SWTBotTreeItem child : root.getItems()) {
                    if (child.getText().contains(childId)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void executeCommand(String commandId) {
        try {
            org.eclipse.ui.PlatformUI.getWorkbench().getService(org.eclipse.ui.handlers.IHandlerService.class)
                    .executeCommand(commandId, null);
        } catch (Exception failed) {
            throw new AssertionError("could not execute " + commandId, failed);
        }
    }

    private static DefaultCondition condition(BooleanSupplier test, String failure) {
        return new DefaultCondition() {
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
}
