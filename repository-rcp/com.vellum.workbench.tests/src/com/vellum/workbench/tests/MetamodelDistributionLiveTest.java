package com.vellum.workbench.tests;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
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
import com.vellum.workbench.emf.WorkbenchMetamodelDistribution;
import com.vellum.workbench.emf.WorkbenchMetamodels;
import com.vellum.workbench.ui.actions.Checkouts;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelDistribution;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Instant;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

/**
 * B(i) wired into the RCP share and checkout flows (drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.8): sharing a project <b>uploads</b> its {@code .ecore}
 * metamodel, and checking a project out <b>fetches-and-registers</b> its metamodel when the workbench lacks it — both
 * through the {@link MetamodelDistribution} seam the EMF layer binds. Uses dynamic metamodels absent from the global
 * registry so "the workbench lacks it" is literally true. Requires a display ({@code xvfb-run}).
 */
public class MetamodelDistributionLiveTest extends WorkbenchBotTest {

    private RepositoryHttpServer server;
    private RepositorySession session;

    @Before
    public void bindDistribution() {
        // Guarantee the EMF-layer seam is bound regardless of start-up timing (idempotent).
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
    public void shareUploadsTheProjectsMetamodel() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // This workbench authored the metamodel — register it so share can produce its .ecore.
        String nsUri = "http://vellum.test/dist-share/1.0";
        EPackage metamodel = noteMetamodel(nsUri, "share");
        WorkbenchMetamodels.registry().register(metamodel);

        session = connect();
        String projectId = uniqueProjectId(workspace, "dist-share-scenario");
        provisionDynamicModel(workspace, metamodel, nsUri, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () -> {
            WorkbenchSession.setRepositorySession(session);
            ShareActions.shareLocal(session, workspace, node, projectId, "Initial share");
        });

        // Share published the metamodel to the server-wide catalog (B(ii)), keyed by nsURI — served back byte-for-byte.
        byte[] fromCatalog = session.client().catalogMetamodel(nsUri);
        assertNotNull("share published the project's metamodel to the catalog", fromCatalog);
        assertArrayEquals("the published metamodel is the workbench's .ecore for this project",
                EmfMetamodels.toEcoreBundle(metamodel), fromCatalog);
        // Preferring the catalog means no duplicate per-project attachment (B(i)) is written.
        assertNull("share does not also write a per-project copy when the catalog accepted it",
                session.client().downloadMetamodel(projectId));
    }

    @Test
    public void checkoutFetchesFromTheCatalogAndRegistersAMetamodelTheWorkbenchLacks() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        session = connect();
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        // A project shared by "another workbench": its metamodel is dynamic and this workbench does not have it, but the
        // server holds the .ecore in the server-wide catalog (B(ii)) — no per-project copy.
        String nsUri = "http://vellum.test/dist-checkout/1.0";
        EPackage metamodel = noteMetamodel(nsUri, "checkout");
        assertFalse("this workbench must not already have the metamodel",
                WorkbenchMetamodels.registry().isRegistered(nsUri));

        String projectId = uniqueProjectId(workspace, "dist-checkout-scenario");
        Project project = dynamicProject(metamodel, nsUri, projectId);
        LogMessage log = new LogMessage("alice", Instant.EPOCH, "share");
        session.client().share(projectId, project, log, nsUri);
        session.client().putCatalogMetamodel(nsUri, EmfMetamodels.toEcoreBundle(metamodel));

        // The exact fetch-and-register step Checkouts.checkout runs — it prefers the catalog (by nsURI) — driven
        // directly so its confirmation modal doesn't disturb the shared workbench.
        Checkouts.ensureMetamodel(session, projectId);

        // Checkout fetched-and-registered the metamodel — the workbench can now resolve it, with its structure.
        assertTrue("checkout registered the project's metamodel", WorkbenchMetamodels.registry().isRegistered(nsUri));
        assertNotNull("the fetched metamodel resolves with its structure",
                WorkbenchMetamodels.registry().resolve(nsUri).orElseThrow().getEClassifier("Note"));
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private RepositorySession connect() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        return RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
    }

    private static void provisionDynamicModel(WorkspaceView workspace, EPackage metamodel, String nsUri, String id) {
        Project project = dynamicProject(metamodel, nsUri, id);
        workspace.createLocal(id, id, project);
    }

    private static Project dynamicProject(EPackage metamodel, String nsUri, String id) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(id + ".xmi"));
        EClass note = (EClass) metamodel.getEClassifier("Note");
        EObject noteObject = metamodel.getEFactoryInstance().create(note);
        noteObject.eSet(note.getEStructuralFeature("title"), id + " note");
        resource.getContents().add(noteObject);
        return mapper.toStructuredProject(resource, "Notes", nsUri);
    }

    /** A minimal dynamic metamodel — a {@code Note} with a {@code title} — absent from the global registry. */
    private static EPackage noteMetamodel(String nsUri, String prefix) {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName(prefix);
        pkg.setNsPrefix(prefix);
        pkg.setNsURI(nsUri);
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
