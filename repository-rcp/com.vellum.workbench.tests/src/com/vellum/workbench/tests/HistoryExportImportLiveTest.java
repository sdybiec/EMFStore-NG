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
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.emf.common.util.URI;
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
 * End-to-end history export/import over the real stack (kit gateway → HTTP → secured server): shares a project, commits
 * onto it, exports its full history to a bundle (through {@code RepositoryGateway.exportHistory}), writes it to a file
 * and reads it back (as the RCP handlers do), then imports it as a new project and confirms the server lists it. No
 * UI is driven — this pins the transport/security/round-trip that the Export/Import commands wrap.
 */
public class HistoryExportImportLiveTest extends WorkbenchBotTest {

    private static final String MODEL_NAME = "Extended Library";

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
    public void exportsAndImportsAProjectHistoryOverTheWire() throws Exception {
        Shared shared = bootShareAndCommit("export-scenario");
        RepositoryGateway gateway = shared.gateway();
        SessionId sessionId = shared.sessionId();
        RepositoryService service = shared.service();
        String projectId = shared.projectId();
        Version committed = shared.committed();

        // Export the full history, round-trip it through a file (as the handlers do).
        byte[] bundle = gateway.exportHistory(sessionId, projectId);
        assertNotNull(bundle);
        assertTrue("the bundle has content", bundle.length > 0);
        bundleFile = Files.createTempFile("vellum-history", ".vellumhistory");
        Files.write(bundleFile, bundle);
        byte[] readBack = Files.readAllBytes(bundleFile);

        // The imported project is a new one on the server, not yet present.
        String importedId = projectId + "-copy";
        assertFalse("the import target does not exist yet",
                gateway.listProjects(sessionId).stream().anyMatch(p -> p.projectId().equals(importedId)));

        gateway.importHistory(sessionId, importedId, readBack);

        // The server now lists the imported project with the same head version as the source.
        assertTrue("the imported project is listed on the server",
                gateway.listProjects(sessionId).stream().anyMatch(p -> p.projectId().equals(importedId)));
        assertTrue("the imported project's trunk history matches the source length",
                service.getHistory(importedId, "trunk").size() == service.getHistory(projectId, "trunk").size());
        assertTrue("the imported head has the same version id",
                service.getHistory(importedId, "trunk").get(service.getHistory(importedId, "trunk").size() - 1)
                        .id().equals(committed.id()));

        // Show both the original project and its imported copy under the server root in the live view, and screenshot.
        UIThreadRunnable.syncExec((VoidResult) () -> ModelRepositoriesView.refreshAllAsync());
        SWTBotView repositories = bot.viewById("com.vellum.workbench.ui.modelRepositories");
        repositories.show();
        SWTBotTree tree = showViewTree("com.vellum.workbench.ui.modelRepositories");
        bot.waitUntil(condition(() -> serverRootHas(tree, projectId) && serverRootHas(tree, importedId),
                "the original and imported projects did not both appear under the server root"));
        SWTUtils.captureScreenshot("target/screenshots/model-repositories-history-export-import.png");
    }

    /**
     * B(iii) over the real stack: a history export bundles the project's {@code .ecore} metamodel, so the file is
     * self-contained. Exports real server history, packs it with the project's metamodel (as
     * {@link ExportHistoryHandler} does), round-trips through a file, and confirms the bundle is portable, that unpack
     * recovers the exact history bytes plus the metamodel, that the bundled bytes alone reconstruct the metamodel's
     * structure (independent of any registry the importer happens to have), and that importing the unpacked history
     * still lands the project on the metamodel-agnostic server.
     */
    @Test
    public void bundlesTheProjectsMetamodelIntoASelfContainedHistoryExport() throws Exception {
        Shared shared = bootShareAndCommit("portable-scenario");
        RepositoryGateway gateway = shared.gateway();
        SessionId sessionId = shared.sessionId();
        RepositoryService service = shared.service();
        String projectId = shared.projectId();

        byte[] history = gateway.exportHistory(sessionId, projectId);
        assertNotNull(history);
        assertFalse("plain server history is not itself a portable bundle", PortableHistoryBundle.isPortable(history));

        // Pack the metamodel alongside the history — the exact assembly the export handler performs.
        Map<String, byte[]> metamodels = EmfMetamodels.toEcore(EXTLibraryPackage.eINSTANCE);
        assertTrue("the project's metamodel is bundled by nsURI",
                metamodels.containsKey(EXTLibraryPackage.eNS_URI));
        byte[] packed = PortableHistoryBundle.pack(history, metamodels);

        bundleFile = Files.createTempFile("vellum-portable", ".vellumhistory");
        Files.write(bundleFile, packed);
        byte[] readBack = Files.readAllBytes(bundleFile);
        assertTrue("the written file is a portable bundle", PortableHistoryBundle.isPortable(readBack));

        PortableHistoryBundle.Contents contents = PortableHistoryBundle.unpack(readBack);
        assertTrue("unpack recovers the exact history bytes", Arrays.equals(history, contents.history()));
        assertTrue("unpack recovers the bundled metamodel",
                contents.metamodels().containsKey(EXTLibraryPackage.eNS_URI));

        // The bundled bytes alone reconstruct the metamodel — no dependency on a registry the importer already has.
        EPackage reconstructed = onlyPackage(contents.metamodels().get(EXTLibraryPackage.eNS_URI));
        assertTrue("the reconstructed metamodel keeps its nsURI",
                EXTLibraryPackage.eNS_URI.equals(reconstructed.getNsURI()));
        assertNotNull("the reconstructed metamodel keeps its Library classifier",
                reconstructed.getEClassifier("Library"));

        // registerInto is a no-op for a client that already has the metamodel (it keeps its own, richer one) — but the
        // registry can still resolve it, so the imported project is openable.
        MetamodelRegistry registry = new MetamodelRegistry();
        assertTrue("the workbench already resolves this metamodel", registry.isRegistered(EXTLibraryPackage.eNS_URI));
        assertTrue("nothing new is registered when the client already has it",
                EmfMetamodels.registerInto(registry, contents.metamodels()).isEmpty());

        // The unpacked history still imports onto the metamodel-agnostic server as a fresh project.
        String importedId = projectId + "-portable";
        gateway.importHistory(sessionId, importedId, contents.history());
        assertTrue("the imported project is listed on the server",
                gateway.listProjects(sessionId).stream().anyMatch(p -> p.projectId().equals(importedId)));
        assertTrue("the imported trunk history matches the source length",
                service.getHistory(importedId, "trunk").size() == service.getHistory(projectId, "trunk").size());
    }

    /** The sole {@link EPackage} in an {@code .ecore} blob, reconstructed from its bytes with no registry involved. */
    private static EPackage onlyPackage(byte[] ecore) {
        List<EPackage> packages = EmfMetamodels.fromEcore(ecore);
        assertTrue("exactly one package in the bundled metamodel", packages.size() == 1);
        return packages.get(0);
    }

    /** Boots a secured HTTP server, connects as alice (ADMIN of the shared project), shares a model, and commits once. */
    private Shared bootShareAndCommit(String base) throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        String projectId = uniqueProjectId(workspace, base);
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));

        // Commit an edit so the history has more than the empty baseline.
        ProjectSpace space = node.open();
        ModelElementId libraryId = elementOfType(space.project(), "Library");
        LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");
        Version committed = service.commit(projectId, "trunk",
                new ChangePackage(List.of((AbstractOperation) new AttributeOperation(libraryId, "name", null, "Renamed")), log), log);
        assertNotNull(committed);
        return new Shared(session, service, session.repositories(),
                session.connection().session().orElseThrow().session(), projectId, committed);
    }

    /** Handles from a booted-and-shared fixture, so both round-trip tests share the same setup. */
    private record Shared(RepositorySession session, RepositoryService service, RepositoryGateway gateway,
            SessionId sessionId, String projectId, Version committed) {
    }

    /** Whether the (single) server root lists a project whose row contains {@code projectId}. */
    private static boolean serverRootHas(SWTBotTree tree, String projectId) {
        for (org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem root : tree.getAllItems()) {
            root.expand();
            for (org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem child : root.getItems()) {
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

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static ModelElementId elementOfType(Project project, String type) {
        for (ModelElementId id : project.elementIds()) {
            if (type.equals(project.element(id).type())) {
                return id;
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
}
