package com.vellum.workbench.tests;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotNull;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * Double-clicking a <b>File</b> node in the Model Explorer opens its blob (drill-down
 * {@code vellum-rcp-file-attachments.md}) — the file counterpart to opening a model on double-click. Connects to an
 * in-memory server, attaches a file to a local project and uploads its blob, then double-clicks the File node and
 * asserts the {@code openAttachment} path downloaded the blob and handed the exact bytes to the OS opener.
 *
 * <p>The OS launch is captured through the {@link BlobActions#opener} seam rather than actually spawning an external
 * program — meaningless, and unassertable, on a headless CI display. Requires a display ({@code xvfb-run}).
 */
public class OpenAttachmentDoubleClickLiveTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String FILE_NAME = "readme.txt";
    private static final byte[] CONTENT = "hello from a vellum attachment".getBytes(StandardCharsets.UTF_8);

    private RepositoryHttpServer server;
    private final Consumer<Path> defaultOpener = BlobActions.opener;

    @After
    public void tearDown() {
        BlobActions.opener = defaultOpener;
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void doubleClickOnFileOpensTheBlob() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // A connected session — the open-attachment path builds its BlobService over the session's client (and reports
        // "connect first" without one). The blob never leaves the client here: it is attached (cached locally) and the
        // Open reads it straight from that cache, so no server-side blob store is needed.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        // A local project to hang the attachment on. Attach through the shared per-project BlobService (the same
        // instance the Open handler resolves), so the just-attached bytes sit in the cache the Open reads — exactly
        // how a user attaches then opens before committing.
        String projectId = uniqueProjectId(workspace, "open-attachment-doubleclick");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView projectView = workspace.project(projectId).orElseThrow();
        BlobService blobs = BlobActions.blobsFor(null, projectView);
        assertNotNull("a connected session yields a blob service", blobs);
        blobs.attach("", FILE_NAME, CONTENT, "text/plain");

        // Capture the OS-open step so the assertion sees the bytes the workbench would have handed to the OS.
        AtomicReference<Path> opened = new AtomicReference<>();
        BlobActions.opener = opened::set;

        // Show the Model Explorer, find the File node, and double-click it.
        SWTBotTree tree = showViewTree(MODEL_EXPLORER_ID);
        SWTBotTreeItem fileNode = findFileNode(tree, projectId);
        assertNotNull("the attached '" + FILE_NAME + "' file node appears in the Model Explorer", fileNode);
        fileNode.select();
        fileNode.doubleClick();

        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return opened.get() != null;
            }

            @Override
            public String getFailureMessage() {
                return "double-clicking the file node never opened its blob";
            }
        });

        assertArrayEquals("double-click opened the blob with its exact bytes",
                CONTENT, Files.readAllBytes(opened.get()));
    }

    /** Expands the project row and returns its {@value #FILE_NAME} File node, waiting for it to appear. */
    private SWTBotTreeItem findFileNode(SWTBotTree tree, String projectId) {
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return fileNodeOf(tree, projectId) != null;
            }

            @Override
            public String getFailureMessage() {
                return "the '" + FILE_NAME + "' file node of " + projectId + " never appeared in the Model Explorer";
            }
        });
        return fileNodeOf(tree, projectId);
    }

    private static SWTBotTreeItem fileNodeOf(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem project : tree.getAllItems()) {
            if (project.getText().contains(projectId)) {
                project.expand();
                for (SWTBotTreeItem child : project.getItems()) {
                    if (FILE_NAME.equals(child.getText())) {
                        return child;
                    }
                }
            }
        }
        return null;
    }

    /** Build a tiny Extended Library model and create it as a LOCAL project (an ordinary project to attach a file to). */
    private static void provisionLocalModel(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("attach.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("Attachment Host Library");
        resource.getContents().add(library);
        Project project = mapper.toStructuredProject(resource, "Extended Library", EXTLibraryPackage.eNS_URI);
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
