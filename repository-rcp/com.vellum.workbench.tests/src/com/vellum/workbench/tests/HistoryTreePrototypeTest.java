package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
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
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.BookCategory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.Writer;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * The tree-based History Browser (history-browser tree Phase 1): after sharing a model to an in-process server (which
 * mints v0 carrying the model's create operations), the History Browser is a <b>tree</b> whose version row
 * <b>expands into its change package</b> — the individual operations, element-aware and kind-iconed, exactly like the
 * Commit/Update surfaces. Selects the shared project in the Model Explorer to bind the browser, expands the version,
 * asserts the change rows materialize, and screenshots the expanded tree. Skipped when the workspace is not loaded;
 * requires a display ({@code xvfb-run}).
 */
public class HistoryTreePrototypeTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String HISTORY_BROWSER_ID = "com.vellum.workbench.ui.historyBrowser";
    private static final String MODEL_NAME = "Extended Library";

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        onUiThread((VoidResult) () -> {
            WorkbenchSession.setRepositorySession(null);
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
    public void aVersionRowExpandsIntoItsChangePackage() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // 1. Boot the in-process server, connect, and Share a model — Share mints v0 with the model's create ops.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));
        assertNotNull("connected to the in-process server", WorkbenchSession.repositorySession());

        String projectId = uniqueProjectId(workspace, "history-tree-scenario");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        assertTrue("the project is shared (has server history)",
                workspace.project(projectId).orElseThrow().state().isOnServer());

        // 1b. Commit a few edits so there is a real version graph to draw (v0, the shared root, is an empty baseline).
        //     Each rename of the library gives the next version a real, expandable change set.
        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        ModelElementId libraryId = onItsModelThread(space, p -> elementOfType(p, "Library"));
        assertNotNull("the shared model has a Library element", libraryId);
        SyncGateway sync = new ControllerSyncGateway(session.client(), space);
        String[] names = {"History Tree Library", "Fixed Orders for March", "Fixed Orders for April",
                "Added Invoice for Thunderbird"};
        for (int i = 1; i < names.length; i++) {
            space.record(new AttributeOperation(libraryId, "name", names[i - 1], names[i]));
            new CommitViewModel(projectId, sync).commit("alice", names[i]);
        }
        // Leave one uncommitted edit so the synthetic Local revision row (Phase 3) appears on top.
        space.record(new AttributeOperation(libraryId, "name", names[names.length - 1], "Uncommitted working change"));
        assertTrue("there is a pending (uncommitted) change", space.hasPendingOperations());

        // 2. Bring the History Browser to the front and bind it by selecting the shared project in the Model Explorer.
        SWTBotView historyView = bot.viewById(HISTORY_BROWSER_ID);
        historyView.show();
        SWTBotView explorer = bot.viewById(MODEL_EXPLORER_ID);
        explorer.show();
        SWTBotTree explorerTree = showViewTree("com.vellum.workbench.ui.modelExplorer");
        projectRow(explorerTree, projectId).select();

        // 3. The browser shows the Local revision row (Phase 3) atop the version graph (Phase 2). Screenshot collapsed…
        historyView.show();
        SWTBotTree historyTree = showViewTree("com.vellum.workbench.ui.historyBrowser");
        bot.waitUntil(condition(() -> historyTree.getAllItems().length >= names.length + 1,
                "the Local revision row + committed versions did not all appear"));
        assertEquals(LOCAL_REVISION, historyTree.getAllItems()[0].getText());
        SWTUtils.captureScreenshot("target/screenshots/history-graph.png");

        // …then expand each version into its change package (Phase 1) and screenshot that.
        for (SWTBotTreeItem versionRow : historyTree.getAllItems()) {
            versionRow.expand();
        }
        bot.waitUntil(condition(() -> anyExpandedIntoChanges(historyTree),
                "no version row expanded into its change package"));

        assertTrue("a version expands into change rows", anyExpandedIntoChanges(historyTree));
        SWTUtils.captureScreenshot("target/screenshots/history-tree.png");
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** The synthetic row for uncommitted edits, whose children need no server read — see below. */
    private static final String LOCAL_REVISION = "Local revision";

    /**
     * Whether any <b>version</b> row has materialized child <em>change</em> rows after being expanded.
     *
     * <p>The placeholder is excluded by name, and that is the whole point of the name. A version's change
     * package is read in the background, so an expanded row shows one
     * {@link com.vellum.workbench.ui.HistoryBrowserView#READING_CHANGES} child until the read lands — which is
     * a child, so counting children alone would let this test pass on exactly the state that means the change
     * rows have NOT arrived.
     *
     * <p><b>The Local revision row is excluded too, and that exclusion is the whole assertion.</b> This method
     * used to scan every row, and it was green for a reason that had nothing to do with its name: the fixture
     * leaves one uncommitted edit on purpose, so the synthetic Local revision row appears, and <em>its</em>
     * children come from {@code local.pending()} with no round trip at all. Counters over the whole UI suite
     * found 19 placeholders handed to version rows, zero change-package fetches, and every real operation child
     * in the suite rendered under that one row — so "a version row expands into its change package" was being
     * asserted of a row that is not a version. The ledger entry for 2026-11-02 has the figures; the fetch
     * trigger that makes this assertable was added in the same commit as this exclusion.
     */
    private static boolean anyExpandedIntoChanges(SWTBotTree tree) {
        for (SWTBotTreeItem row : tree.getAllItems()) {
            if (LOCAL_REVISION.equals(row.getText())) {
                continue; // its children are local edits, not a change package read from the server
            }
            for (SWTBotTreeItem child : row.getItems()) {
                if (!com.vellum.workbench.ui.HistoryBrowserView.READING_CHANGES.equals(child.getText())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The id of the first element of the given metamodel type in the project (e.g. the Library). */
    private static ModelElementId elementOfType(Project project, String type) {
        for (ModelElementId id : project.elementIds()) {
            if (type.equals(project.element(id).type())) {
                return id;
            }
        }
        return null;
    }

    private static SWTBotTreeItem projectRow(SWTBotTree tree, String projectId) {
        for (SWTBotTreeItem row : tree.getAllItems()) {
            if (row.getText().contains(projectId)) {
                return row;
            }
        }
        throw new AssertionError("project row for " + projectId + " not found in the Model Explorer");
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
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("history-tree-scenario.xmi"));
        EXTLibraryFactory factory = EXTLibraryFactory.eINSTANCE;

        Library library = factory.createLibrary();
        library.setName("History Tree Library");
        resource.getContents().add(library);

        Writer writer = factory.createWriter();
        writer.setFirstName("Ada");
        writer.setLastName("Lovelace");
        library.getWriters().add(writer);

        Book book = factory.createBook();
        book.setTitle("Analytical Engine");
        book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
        book.setCopies(2);
        book.setAuthor(writer);
        library.getStock().add(book);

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
