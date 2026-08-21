package com.vellum.workbench.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.emf.PortableHistoryBundle;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Version;
import com.vellum.workbench.ui.ModelRepositoriesView;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * B(iii) in the live view: a <b>self-contained</b> history export re-imports onto a workbench that never had the
 * project's metamodel. To make "never had it" literally true, the project uses a <em>dynamic</em> metamodel
 * ({@value #NS_URI}) that is absent from EMF's global {@link EPackage.Registry} — so a fresh {@link MetamodelRegistry}
 * genuinely cannot resolve it until the bundle supplies it. The test shares that project, exports its history, packs the
 * metamodel alongside as a {@link PortableHistoryBundle} (as {@code ExportHistoryHandler} does), writes/reads the
 * {@code .vellumhistory} file, proves an importer that lacked the metamodel gains it from the file alone, imports the
 * history onto the metamodel-agnostic server, and captures both the original and the self-contained copy under the
 * server root in the live Model Repositories view.
 */
public class SelfContainedHistoryLiveTest extends WorkbenchBotTest {

    private static final String NS_URI = "http://vellum.test/selfcontained/1.0";

    private RepositoryHttpServer server;
    private Path bundleFile;

    @After
    public void tearDown() throws Exception {
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
        if (bundleFile != null) {
            Files.deleteIfExists(bundleFile);
        }
    }

    @Test
    public void aSelfContainedExportReImportsOnAWorkbenchThatLacksTheMetamodel() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // A dynamic metamodel the workbench does not have out of the box — so "lacks it" is real, not staged.
        EPackage metamodel = noteMetamodel();
        assertFalse("the dynamic metamodel must not be globally registered for this test to mean anything",
                EPackage.Registry.INSTANCE.containsKey(NS_URI));

        // Boot a server, connect (alice becomes ADMIN of what she shares), and share a project of that dynamic type.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        String projectId = uniqueProjectId(workspace, "notes-scenario");
        provisionDynamicModel(workspace, metamodel, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));

        // Commit an edit so the exported history is more than the baseline.
        ProjectSpace space = node.open();
        ModelElementId noteId = elementOfType(space.project(), "Note");
        LogMessage log = new LogMessage("alice", Instant.EPOCH, "rename");
        Version committed = service.commit(projectId, "trunk",
                new ChangePackage(List.of((AbstractOperation) new AttributeOperation(noteId, "title", null, "Renamed")), log), log);
        assertNotNull(committed);

        RepositoryGateway gateway = session.repositories();
        SessionId sessionId = session.connection().session().orElseThrow().session();

        // Export the history and pack the metamodel alongside it — the self-contained file the export handler writes.
        byte[] history = gateway.exportHistory(sessionId, projectId);
        Map<String, byte[]> metamodels = EmfMetamodels.toEcore(metamodel);
        assertTrue("the dynamic metamodel is bundled by nsURI", metamodels.containsKey(NS_URI));
        bundleFile = Files.createTempFile("vellum-selfcontained", ".vellumhistory");
        Files.write(bundleFile, PortableHistoryBundle.pack(history, metamodels));
        byte[] readBack = Files.readAllBytes(bundleFile);
        assertTrue("the file on disk is a self-contained portable bundle", PortableHistoryBundle.isPortable(readBack));

        // An importer that never had the metamodel gains it from the file alone (the crux of "self-contained").
        PortableHistoryBundle.Contents contents = PortableHistoryBundle.unpack(readBack);
        MetamodelRegistry importer = new MetamodelRegistry();
        assertFalse("the importing workbench does not have the metamodel yet", importer.isRegistered(NS_URI));
        Set<String> registered = EmfMetamodels.registerInto(importer, contents.metamodels());
        assertTrue("the bundled metamodel registers on the importer", registered.contains(NS_URI));
        assertNotNull("and resolves with its structure — the imported project is now openable",
                importer.resolve(NS_URI).orElseThrow().getEClassifier("Note"));

        // Import the (unpacked) history onto the metamodel-agnostic server as a fresh project.
        String importedId = projectId + "-shared";
        gateway.importHistory(sessionId, importedId, contents.history());
        assertTrue("the imported project is listed on the server",
                gateway.listProjects(sessionId).stream().anyMatch(p -> p.projectId().equals(importedId)));
        assertTrue("the imported trunk history matches the source length",
                service.getHistory(importedId, "trunk").size() == service.getHistory(projectId, "trunk").size());

        // Show both the original and its self-contained copy under the server root in the live view, and screenshot.
        UIThreadRunnable.syncExec((VoidResult) () -> ModelRepositoriesView.refreshAllAsync());
        SWTBotView repositories = bot.viewById("com.vellum.workbench.ui.modelRepositories");
        repositories.show();
        SWTBotTree tree = showViewTree("com.vellum.workbench.ui.modelRepositories");
        bot.waitUntil(condition(() -> serverRootHas(tree, projectId) && serverRootHas(tree, importedId),
                "the original and self-contained-copy projects did not both appear under the server root"));
        SWTUtils.captureScreenshot("target/screenshots/model-repositories-self-contained-history.png");
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** A minimal dynamic metamodel — a {@code Note} with a {@code title} — that is not in the global registry. */
    private static EPackage noteMetamodel() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("selfcontained");
        pkg.setNsPrefix("sc");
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

    private static void provisionDynamicModel(WorkspaceView workspace, EPackage metamodel, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        EClass note = (EClass) metamodel.getEClassifier("Note");
        EObject noteObject = metamodel.getEFactoryInstance().create(note);
        noteObject.eSet(note.getEStructuralFeature("title"), projectId + " note");
        resource.getContents().add(noteObject);
        Project project = mapper.toStructuredProject(resource, "Notes", NS_URI);
        workspace.createLocal(projectId, projectId, project);
    }

    private static ModelElementId elementOfType(Project project, String type) {
        for (ModelElementId id : project.elementIds()) {
            if (type.equals(project.element(id).type())) {
                return id;
            }
        }
        return null;
    }

    /** Whether the (single) server root lists a project whose row contains {@code projectId}. */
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

    private static org.eclipse.swtbot.swt.finder.waits.DefaultCondition condition(
            java.util.function.BooleanSupplier test, String failure) {
        return new org.eclipse.swtbot.swt.finder.waits.DefaultCondition() {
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
