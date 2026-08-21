package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.history.HistoryGraphLayout;
import com.humanfactor.emf.repository.clientkit.history.HistoryModel;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Instant;
import java.util.List;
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
 * The version graph is wired into the <b>live</b> History Browser: after a real {@code feature} branch is created on
 * the in-process server, the browser (which now binds {@code HistoryModel} in all-branches mode) shows the full DAG —
 * a trunk lane and a feature lane forking at the branch point — not a single branch's linear history. Seeds the branch
 * through the real {@code RepositoryService}, checks the aggregated model reports two lanes over the live gateway, then
 * binds the view and screenshots the multi-lane graph. Requires a display ({@code xvfb-run}).
 */
public class HistoryBranchGraphLiveTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
    private static final String HISTORY_BROWSER_ID = "com.vellum.workbench.ui.historyBrowser";
    private static final String MODEL_NAME = "Extended Library";

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        UIThreadRunnable.syncExec((VoidResult) () -> {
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
    public void theLiveBrowserShowsTrunkAndAFeatureBranchLane() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // 1. Boot the in-process server (holding the raw service so we can seed a branch directly) and connect + share.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(session));
        assertNotNull("connected to the in-process server", WorkbenchSession.repositorySession());

        String projectId = uniqueProjectId(workspace, "branch-graph-scenario");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        UIThreadRunnable.syncExec((VoidResult) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        assertTrue("the project is shared", workspace.project(projectId).orElseThrow().state().isOnServer());

        // 2. Seed a real branch-and-merge on the server: commit on trunk, fork a `feature` branch, commit on each,
        //    then merge the feature branch back into trunk — the DAG now has two lanes and a merge edge.
        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        ModelElementId libraryId = elementOfType(space.project(), "Library");
        assertNotNull("the shared model has a Library element", libraryId);
        LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");
        Version trunk1 = service.commit(projectId, "trunk", rename(libraryId, "Fixed Orders for March", log), log);
        service.createBranch(projectId, trunk1.id(), "feature");
        Version feature = service.commit(projectId, "feature",
                rename(libraryId, "Experiment on the feature branch", log), log);
        service.commit(projectId, "trunk", rename(libraryId, "Added Invoice on trunk", log), log);
        service.commitMerge(projectId, "trunk", feature.id(),
                rename(libraryId, "Merge feature into trunk", log), log);

        // 2b. Leave one uncommitted local edit on the open space so the synthetic Local revision row (Phase 3)
        //     appears atop the live branch graph — the working copy sits above the committed versions.
        space.record(new AttributeOperation(libraryId, "name", null, "Uncommitted working change"));
        assertTrue("there is a pending (uncommitted) change", space.hasPendingOperations());

        // 3. Over the live gateway, the all-branches model reports the two lanes and the merge.
        HistoryGateway gateway = session.history();
        HistoryModel graph = new HistoryModel(gateway, projectId, "trunk", null, true);
        graph.refresh();
        assertTrue("the live history reports a feature branch", graph.branches().contains("feature"));
        assertTrue("the aggregated graph has two lanes",
                HistoryGraphLayout.of(graph.rows()).laneCount() >= 2);
        assertTrue("the graph carries a merge commit (mergedFrom)",
                graph.rows().stream().anyMatch(r -> r.entry().mergedFrom() != null));

        // 4. Bind the live History Browser to the project and screenshot the branch-and-merge graph.
        SWTBotView historyView = bot.viewById(HISTORY_BROWSER_ID);
        historyView.show();
        SWTBotView explorer = bot.viewById(MODEL_EXPLORER_ID);
        explorer.show();
        projectRow(showViewTree("com.vellum.workbench.ui.modelExplorer"), projectId).select();

        historyView.show();
        SWTBotTree historyTree = showViewTree("com.vellum.workbench.ui.historyBrowser");
        bot.waitUntil(condition(() -> historyTree.getAllItems().length >= 6,
                "the Local revision row + branch/merge versions did not all appear in the History Browser"));
        assertEquals("the Local revision row sits atop the graph", "Local revision",
                historyTree.getAllItems()[0].getText());
        SWTUtils.captureScreenshot("target/screenshots/history-branch-live.png");

        // 5. Expand every version into its change package and screenshot the expanded branch-and-merge graph — the
        //    two lanes (and the merge edge) run continuously through the disclosed change rows via the pass-through lanes.
        for (SWTBotTreeItem versionRow : historyTree.getAllItems()) {
            versionRow.expand();
        }
        bot.waitUntil(condition(() -> anyExpandedIntoChanges(historyTree),
                "no version row expanded into its change package"));
        assertTrue("a version expands into change rows", anyExpandedIntoChanges(historyTree));
        SWTUtils.captureScreenshot("target/screenshots/history-branch-live-expanded.png");
    }

    /** Whether any version row has materialized child (change) rows after being expanded. */
    private static boolean anyExpandedIntoChanges(SWTBotTree tree) {
        for (SWTBotTreeItem row : tree.getAllItems()) {
            if (row.getItems().length > 0) {
                return true;
            }
        }
        return false;
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static ChangePackage rename(ModelElementId library, String to, LogMessage log) {
        AbstractOperation op = new AttributeOperation(library, "name", null, to);
        return new ChangePackage(List.of(op), log);
    }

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
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("branch-graph-scenario.xmi"));
        EXTLibraryFactory factory = EXTLibraryFactory.eINSTANCE;

        Library library = factory.createLibrary();
        library.setName("Branch Graph Library");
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
