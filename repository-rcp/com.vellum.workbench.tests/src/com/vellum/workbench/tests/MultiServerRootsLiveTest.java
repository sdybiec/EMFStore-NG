package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.function.BooleanSupplier;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * The P1 multi-server prototype: the Model Repositories view renders <b>one root per connected server</b>. Boots two
 * independent in-process servers, connects a session to each, shares a distinct project on each, and registers both
 * via {@link WorkbenchSession#addRepositorySession}. The view then shows two server roots — {@code localhost:<portA>}
 * and {@code localhost:<portB>} — each with its own project beneath it. Requires a display ({@code xvfb-run}).
 */
public class MultiServerRootsLiveTest extends WorkbenchBotTest {

    private static final String REPOSITORIES_VIEW_ID = "com.vellum.workbench.ui.modelRepositories";
    private static final String MODEL_NAME = "Extended Library";

    private RepositoryHttpServer serverA;
    private RepositoryHttpServer serverB;

    @After
    public void tearDown() {
        UIThreadRunnable.syncExec((VoidResult) () -> {
            WorkbenchSession.setRepositorySession(null); // clears the whole registry
            org.eclipse.ui.IWorkbenchWindow window = org.eclipse.ui.PlatformUI.getWorkbench()
                    .getActiveWorkbenchWindow();
            if (window != null) {
                window.getShell().forceActive();
            }
        });
        if (serverA != null) {
            serverA.stop();
        }
        if (serverB != null) {
            serverB.stop();
        }
    }

    @Test
    public void theViewShowsOneRootPerConnectedServer() {
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // 1. Two independent in-process servers, each with its own session, connected over localhost.
        serverA = bootServer();
        serverB = bootServer();
        RepositorySession sessionA = RepositoryConnector.connect("localhost", serverA.port(), false, "alice", "pw");
        RepositorySession sessionB = RepositoryConnector.connect("localhost", serverB.port(), false, "alice", "pw");
        assertNotNull(sessionA);
        assertNotNull(sessionB);

        // 2. Share a distinct project on each server so the two roots have visibly different contents.
        String projectA = uniqueProjectId(workspace, "server-a-project");
        String projectB = uniqueProjectId(workspace, "server-b-project");
        shareTo(sessionA, workspace, projectA);
        shareTo(sessionB, workspace, projectB);

        // 3. Register both sessions as roots (P1 multi-server) — the view rebinds on each publish.
        UIThreadRunnable.syncExec((VoidResult) () -> {
            WorkbenchSession.addRepositorySession(sessionA);
            WorkbenchSession.addRepositorySession(sessionB);
        });
        assertTrue("both sessions are registered", WorkbenchSession.repositorySessions().size() == 2);

        // 4. The Model Repositories tree shows two server roots, one per connection, each carrying its project.
        SWTBotView repositories = bot.viewById(REPOSITORIES_VIEW_ID);
        repositories.show();
        SWTBotTree tree = repositories.bot().tree();
        bot.waitUntil(condition(() -> tree.getAllItems().length >= 2,
                "the two server roots did not both appear in the Model Repositories view"));

        String labelA = "localhost:" + serverA.port();
        String labelB = "localhost:" + serverB.port();
        assertTrue("a root for server A (" + labelA + ")", hasRoot(tree, labelA));
        assertTrue("a root for server B (" + labelB + ")", hasRoot(tree, labelB));
        assertTrue("server A's root carries its project", rootHasChild(tree, labelA, projectA));
        assertTrue("server B's root carries its project", rootHasChild(tree, labelB, projectB));

        SWTUtils.captureScreenshot("target/screenshots/model-repositories-multi-server.png");
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static RepositoryHttpServer bootServer() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        return new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
    }

    private static void shareTo(RepositorySession session, WorkspaceModel workspace, String projectId) {
        provisionLocalModel(workspace, projectId);
        ProjectNode node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        assertTrue("the project is shared", workspace.project(projectId).orElseThrow().state().isOnServer());
    }

    private static boolean hasRoot(SWTBotTree tree, String label) {
        for (SWTBotTreeItem root : tree.getAllItems()) {
            if (root.getText().contains(label)) {
                return true;
            }
        }
        return false;
    }

    private static boolean rootHasChild(SWTBotTree tree, String rootLabel, String childId) {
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

    private static void provisionLocalModel(WorkspaceModel workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        EXTLibraryFactory factory = EXTLibraryFactory.eINSTANCE;

        Library library = factory.createLibrary();
        library.setName(projectId + " Library");
        resource.getContents().add(library);

        Project project = mapper.toStructuredProject(resource, MODEL_NAME, EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
    }

    private static String uniqueProjectId(WorkspaceModel workspace, String base) {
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
