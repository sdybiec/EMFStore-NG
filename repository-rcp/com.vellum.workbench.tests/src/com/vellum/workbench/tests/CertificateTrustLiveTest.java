package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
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
import com.vellum.workbench.ui.session.VellumTrustStore;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.io.InputStream;
import java.security.KeyStore;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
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
 * The P6 certificate trust gating shown in the <b>live</b> Model Repositories view: the workbench connects to a
 * self-signed <b>HTTPS</b> server through the real {@link RepositoryConnector} (which uses the managed
 * {@link VellumTrustStore}). The TLS connect is <b>rejected</b> before the server's certificate is imported and
 * <b>succeeds</b> after — then the secured server root appears in the view. Requires a display ({@code xvfb-run}).
 */
public class CertificateTrustLiveTest extends WorkbenchBotTest {

    private static final String REPOSITORIES_VIEW_ID = "com.vellum.workbench.ui.modelRepositories";
    private static final String ALIAS = "vellum-live-server";
    private static final String MODEL_NAME = "Extended Library";

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        VellumTrustStore.get().deleteCertificate(ALIAS); // keep the shared truststore clean for other tests
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void theSelfSignedServerConnectsInTheViewOnlyAfterImportingItsCertificate() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        VellumTrustStore.get().deleteCertificate(ALIAS); // ensure a clean start

        // 1. Boot a self-signed HTTPS server.
        SSLContext serverTls = serverTls();
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, serverTls).withWorkerThreads(16).start();
        int port = server.port();

        // 2. Before importing the certificate, a TLS connect through the real connector is rejected (untrusted).
        assertThrows("a self-signed server must not be trusted before its certificate is imported",
                RuntimeException.class,
                () -> RepositoryConnector.connect("localhost", port, true, "alice", "pw"));

        // 3. Import the server's certificate into the workbench truststore.
        try (InputStream in = getClass().getResourceAsStream("/vellum-server.crt")) {
            VellumTrustStore.get().importCertificate(ALIAS, in.readAllBytes());
        }

        // 4. The same TLS connect now succeeds. Share a project so the secured root has content.
        RepositorySession session = RepositoryConnector.connect("localhost", port, true, "alice", "pw");
        assertNotNull("connected over TLS after importing the certificate", session);
        String projectId = uniqueProjectId(workspace, "tls-scenario");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () -> {
            ShareActions.shareLocal(session, workspace, node, projectId, "Initial share");
            WorkbenchSession.addRepositorySession(session);
        });

        // 5. The secured server root appears in the live Model Repositories view.
        SWTBotView repositories = bot.viewById(REPOSITORIES_VIEW_ID);
        repositories.show();
        SWTBotTree tree = showViewTree("com.vellum.workbench.ui.modelRepositories");
        bot.waitUntil(condition(() -> serverRootHas(tree, "localhost:" + port, projectId),
                "the HTTPS server root with its project did not appear in the Model Repositories view"));
        SWTUtils.captureScreenshot("target/screenshots/model-repositories-tls-trusted.png");
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** Builds the server's TLS context (key + trust) from the shared self-signed test keystore. */
    private SSLContext serverTls() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = getClass().getResourceAsStream("/vellum-test.p12")) {
            keyStore.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, "changeit".toCharArray());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(keyStore);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return context;
    }

    private static boolean serverRootHas(SWTBotTree tree, String rootLabel, String projectId) {
        for (SWTBotTreeItem root : tree.getAllItems()) {
            if (root.getText().contains(rootLabel)) {
                root.expand();
                for (SWTBotTreeItem child : root.getItems()) {
                    if (child.getText().contains(projectId)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static DefaultCondition condition(java.util.function.BooleanSupplier test, String failure) {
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
