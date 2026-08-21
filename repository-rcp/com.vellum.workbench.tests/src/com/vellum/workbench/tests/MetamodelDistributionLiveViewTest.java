package com.vellum.workbench.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.vellum.workbench.emf.WorkbenchMetamodelDistribution;
import com.vellum.workbench.emf.WorkbenchMetamodels;
import com.vellum.workbench.ui.ModelRepositoriesView;
import com.vellum.workbench.ui.actions.Checkouts;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelDistribution;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

/**
 * B(i) in the live view (drill-down {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.8): a project shared by
 * <b>another</b> workbench, on a <b>dynamic metamodel this workbench does not have</b>, is checked out — and because
 * checkout fetches-and-registers the metamodel from the server, the workbench can now resolve it (asserted) and the
 * checked-out project appears in the Model Explorer and under the server root in Model Repositories. Uses a dynamic
 * metamodel absent from the global registry so "the workbench lacks it" is literally true. Requires a display
 * ({@code xvfb-run}).
 */
public class MetamodelDistributionLiveViewTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String REPOSITORIES_VIEW_ID = "com.vellum.workbench.ui.modelRepositories";
    private static final String MODEL_NAME = "Notes";
    private static final String NS_URI = "http://vellum.test/dist-liveview/1.0";

    private RepositoryHttpServer server;
    private RepositorySession session;

    @Before
    public void bindDistribution() {
        MetamodelDistribution.bind(new WorkbenchMetamodelDistribution());
    }

    @After
    public void tearDown() {
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void checkoutFetchesTheMetamodelSoTheProjectIsUsableOnAWorkbenchThatLackedIt() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // Boot, connect, and — as "another workbench" — share a project on a dynamic metamodel this workbench lacks,
        // uploading its .ecore (the B(i) attachment).
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        EPackage metamodel = noteMetamodel();
        assertFalse("this workbench must not already have the metamodel",
                WorkbenchMetamodels.registry().isRegistered(NS_URI));

        String projectId = uniqueProjectId(workspace, "dist-liveview-scenario");
        session.client().share(projectId, dynamicProject(metamodel, projectId),
                new LogMessage("alice", Instant.EPOCH, "share"), NS_URI);
        session.client().uploadMetamodel(projectId, EmfMetamodels.toEcoreBundle(metamodel));

        // Check it out the way Checkouts.checkout does (transport checkout → ensureMetamodel → workspace checkout),
        // driven directly so the confirmation modal doesn't disturb the shared workbench.
        UIThreadRunnable.syncExec((VoidResult) () -> {
            CheckoutResult result = session.client().checkout(projectId, Branch.DEFAULT);
            Checkouts.ensureMetamodel(session, projectId);
            ServerRef origin = session.connection().server().ref();
            workspace.checkout(projectId, projectId, result, origin);
            ModelRepositoriesView.refreshAllAsync();
        });
        assertTrue("checkout fetched-and-registered the metamodel this workbench lacked",
                WorkbenchMetamodels.registry().isRegistered(NS_URI));

        // The checked-out project appears in the Model Explorer; expand it to reveal its (dynamic-metamodel) model node.
        SWTBotView explorer = bot.viewById(MODEL_EXPLORER_ID);
        explorer.show();
        SWTBotTree explorerTree = showViewTree("com.vellum.workbench.ui.modelExplorer");
        assertNotNull("the checked-out project's '" + MODEL_NAME + "' model appears in the Model Explorer",
                findModelNode(explorerTree, projectId));

        // ...and under the server root in Model Repositories. Show that view, then screenshot the workbench.
        SWTBotView repositories = bot.viewById(REPOSITORIES_VIEW_ID);
        repositories.show();
        SWTBotTree repositoriesTree = showViewTree("com.vellum.workbench.ui.modelRepositories");
        bot.waitUntil(condition(() -> serverRootHas(repositoriesTree, projectId),
                "the project did not appear under the server root"));
        SWTUtils.captureScreenshot("target/screenshots/model-metamodel-distribution-checkout.png");
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** Expands the row for {@code projectId} and returns its {@value #MODEL_NAME} model node (waiting for it to appear). */
    private SWTBotTreeItem findModelNode(SWTBotTree tree, String projectId) {
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return modelNodeOf(tree, projectId) != null;
            }

            @Override
            public String getFailureMessage() {
                return "the '" + MODEL_NAME + "' model node of " + projectId + " never appeared in the Model Explorer";
            }
        });
        return modelNodeOf(tree, projectId);
    }

    private static SWTBotTreeItem modelNodeOf(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem project : tree.getAllItems()) {
            if (project.getText().contains(projectId)) {
                project.expand();
                for (SWTBotTreeItem child : project.getItems()) {
                    if (MODEL_NAME.equals(child.getText())) {
                        return child;
                    }
                }
            }
        }
        return null;
    }

    private static boolean serverRootHas(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem root : tree.getAllItems()) {
            root.expand();
            for (SWTBotTreeItem child : root.getItems()) {
                if (child.getText().contains(projectId)) {
                    return true;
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

    private static Project dynamicProject(EPackage metamodel, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        EClass note = (EClass) metamodel.getEClassifier("Note");
        EObject noteObject = metamodel.getEFactoryInstance().create(note);
        noteObject.eSet(note.getEStructuralFeature("title"), "Fetched from the server");
        resource.getContents().add(noteObject);
        return mapper.toStructuredProject(resource, MODEL_NAME, NS_URI);
    }

    private static EPackage noteMetamodel() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("liveview");
        pkg.setNsPrefix("lv");
        pkg.setNsURI(NS_URI);
        EClass note = EcoreFactory.eINSTANCE.createEClass();
        note.setName("Note");
        EAttribute title = EcoreFactory.eINSTANCE.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        note.getEStructuralFeatures().add(title);
        pkg.getEClassifiers().add(note);
        return pkg;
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
