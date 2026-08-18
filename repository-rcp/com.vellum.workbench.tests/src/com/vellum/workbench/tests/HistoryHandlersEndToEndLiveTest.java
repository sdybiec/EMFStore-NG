package com.vellum.workbench.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.PortableHistoryBundle;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.emf.HistoryPortability;
import com.vellum.workbench.emf.WorkbenchMetamodels;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * The Export/Import History handlers wired to the {@link PortableHistoryBundle} <b>end-to-end</b>: drives the handlers'
 * own core ({@link HistoryPortability#exportBytes}/{@link HistoryPortability#importBytes}) over the real gateway → HTTP
 * → secured server and the <b>real workbench metamodel registry</b> — the exact code the {@code ExportHistoryHandler}
 * and {@code ImportHistoryHandler} run once a file path is chosen. Covers both sides:
 * <ul>
 *   <li><b>Export</b> of a project whose metamodel the workbench <em>has</em> (extlibrary) produces a self-contained
 *       bundle that carries the {@code .ecore}.</li>
 *   <li><b>Import</b> of a bundle whose metamodel the workbench <em>lacks</em> (a dynamic metamodel) registers it into
 *       {@link WorkbenchMetamodels the live workbench registry} before the history reaches the metamodel-agnostic
 *       server — so the imported project is openable.</li>
 * </ul>
 */
public class HistoryHandlersEndToEndLiveTest extends WorkbenchBotTest {

    private static final String DYNAMIC_NS_URI = "http://vellum.test/handlers/1.0";

    private RepositoryHttpServer server;
    private Path exportFile;
    private Path importFile;

    @After
    public void tearDown() throws Exception {
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
        if (exportFile != null) {
            Files.deleteIfExists(exportFile);
        }
        if (importFile != null) {
            Files.deleteIfExists(importFile);
        }
    }

    @Test
    public void drivesTheExportAndImportHandlersEndToEnd() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        RepositoryGateway gateway = session.repositories();
        SessionId sessionId = session.connection().session().orElseThrow().session();

        // --- Export handler end-to-end: a metamodel the workbench HAS (extlibrary) is bundled -------------------------
        String exportId = uniqueProjectId(workspace, "handlers-export");
        shareExtlibraryModel(workspace, session, exportId);

        byte[] exported = HistoryPortability.exportBytes(session, exportId); // the export handler's own core
        assertTrue("the workbench has extlibrary, so the export is self-contained",
                HistoryPortability.isSelfContained(exported));
        assertTrue("the export bundles the project's metamodel",
                PortableHistoryBundle.unpack(exported).metamodels().containsKey(EXTLibraryPackage.eNS_URI));
        exportFile = Files.createTempFile("handlers-export", ".vellumhistory");
        Files.write(exportFile, exported);

        // --- Import handler end-to-end: a metamodel the workbench LACKS (dynamic) is registered ----------------------
        EPackage dynamic = noteMetamodel();
        assertFalse("the workbench must not already have the dynamic metamodel (else the test is vacuous)",
                WorkbenchMetamodels.registry().isRegistered(DYNAMIC_NS_URI));

        // A bundle "authored on another workbench": share a project of the dynamic type, then wrap its server history
        // with the dynamic .ecore by value (not via this workbench's registry).
        String dynamicId = uniqueProjectId(workspace, "handlers-dynamic");
        shareDynamicModel(workspace, session, dynamic, dynamicId);
        byte[] dynamicHistory = gateway.exportHistory(sessionId, dynamicId);
        byte[] portable = PortableHistoryBundle.pack(dynamicHistory, EmfMetamodels.toEcore(dynamic));
        importFile = Files.createTempFile("handlers-import", ".vellumhistory");
        Files.write(importFile, portable);
        byte[] readBack = Files.readAllBytes(importFile);

        String importedId = dynamicId + "-imported";
        HistoryPortability.Imported imported =
                HistoryPortability.importBytes(session, importedId, readBack); // the import handler's own core

        assertTrue("the import handler registered the bundled metamodel",
                imported.registeredMetamodels().contains(DYNAMIC_NS_URI));
        assertTrue("the live workbench registry now resolves the metamodel it lacked",
                WorkbenchMetamodels.registry().isRegistered(DYNAMIC_NS_URI));
        assertNotNull("and resolves it with its structure — the imported project is openable",
                WorkbenchMetamodels.registry().resolve(DYNAMIC_NS_URI).orElseThrow().getEClassifier("Note"));
        assertTrue("the imported project landed on the server",
                gateway.listProjects(sessionId).stream().anyMatch(p -> p.projectId().equals(importedId)));
        assertTrue("the imported history matches the source length",
                service.getHistory(importedId, "trunk").size() == service.getHistory(dynamicId, "trunk").size());
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static void shareExtlibraryModel(WorkspaceView workspace, RepositorySession session, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName(projectId + " Library");
        resource.getContents().add(library);
        Project project = mapper.toStructuredProject(resource, "Extended Library", EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
    }

    private static void shareDynamicModel(WorkspaceView workspace, RepositorySession session, EPackage metamodel,
            String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        EClass note = (EClass) metamodel.getEClassifier("Note");
        EObject noteObject = metamodel.getEFactoryInstance().create(note);
        noteObject.eSet(note.getEStructuralFeature("title"), projectId + " note");
        resource.getContents().add(noteObject);
        Project project = mapper.toStructuredProject(resource, "Notes", DYNAMIC_NS_URI);
        workspace.createLocal(projectId, projectId, project);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
    }

    /** A minimal dynamic metamodel — a {@code Note} with a {@code title} — absent from the workbench registry. */
    private static EPackage noteMetamodel() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("handlers");
        pkg.setNsPrefix("hdl");
        pkg.setNsURI(DYNAMIC_NS_URI);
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
