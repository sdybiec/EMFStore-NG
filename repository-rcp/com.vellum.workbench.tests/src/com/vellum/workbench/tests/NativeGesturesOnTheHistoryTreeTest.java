package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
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
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * The History Browser's other gestures, driven by <b>native input</b> rather than by notifying the events a
 * click would have sent.
 *
 * <p>{@link ANativeClickOnTheExpanderReadsTheChangePackageTest} closed the chain for one gesture — a click on
 * an expander reaches the change-package read — and left this: *"a click anywhere else in the workbench. One
 * row, one tree, one expander."* These are the two that bear on what this view does with a server.
 *
 * <h2>Collapse and re-expand, which is where the cache is</h2>
 * The provider caches a version's operations and the expand listener skips a row it already holds, so a user
 * folding a row and opening it again must not pay a second round trip. That guard has never been exercised:
 * every test before this one expanded a row once. Here the gateway counts its own change-set reads, so the
 * claim is a <b>number</b> — one read across expand, collapse and expand again — rather than an absence nobody
 * measured.
 *
 * <h2>The context menu was tried and is not here</h2>
 * A native right-click on a row was posted the same way, and the tree's menu never became visible: the menu
 * object existed with <b>no items</b>, so no {@code MenuDetect} reached JFace's {@code MenuManager}, whose
 * {@code setRemoveAllWhenShown} rebuild is what fills it. Under a window-manager-less X server there is no way
 * to tell "this machine cannot synthesize that gesture" from "the code does not pop the menu", so the test
 * made no claim and was removed rather than left asserting something it could not attribute.
 * {@code HistoryScopeEnablementLiveTest} remains the coverage for what the menu contains and what is enabled,
 * through SWTBot's synthetic menu access.
 *
 * <h2>Finding the expander</h2>
 * By sweeping the indent strip, exactly as the sibling test does and for the reason its class note records at
 * length: SWT exposes no indent API, and two computed offsets missed. The sweep is duplicated rather than
 * shared because the sibling's copy carries that note, and a helper class would separate the technique from
 * the evidence for it.
 *
 * <p>Requires a display ({@code xvfb-run}); skipped, not failed, when the workspace is not loaded or the
 * display refuses to post native events.
 */
public final class NativeGesturesOnTheHistoryTreeTest extends WorkbenchBotTest {

    private static final long PATIENCE_SECONDS = 30;

    private RepositoryHttpServer server;
    private CountingHistory gateway;
    private Tree tree;

    @After
    public void tearDown() {
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
    }

    /**
     * Folding a row and opening it again costs <b>one</b> change-set read, not two.
     *
     * <p>Three native clicks on the same expander — expand, collapse, expand — with the gateway counting. The
     * number is the assertion: the provider's cache and the expand listener's {@code !cache.containsKey} guard
     * are what keep it at one, and neither had been exercised by any test that expanded a row only once.
     */
    @Test
    public void foldingARowAndOpeningItAgainCostsOneRead() {
        SWTBotTree rows = aBoundHistoryBrowser();
        int expander = expanderX(rows);

        clickAt(expander);
        bot.waitUntil(until(() -> hasRealChangeRow(rows),
                () -> "the first expansion never rendered its change rows: " + childTexts(rows)),
                PATIENCE_SECONDS * 1000);
        // One read, and it was the sweep's: finding the expander expanded this row once, waited for the read
        // and folded it again. Re-opening it here renders from the cache, which is why the count is still 1.
        assertEquals("expanding the row read its change set more than once", 1, gateway.reads());

        clickAt(expander);
        bot.waitUntil(until(() -> !expanded(), () -> "the second click did not collapse the row"),
                PATIENCE_SECONDS * 1000);

        clickAt(expander);
        bot.waitUntil(until(this::expanded, () -> "the third click did not re-expand the row"),
                PATIENCE_SECONDS * 1000);
        bot.waitUntil(until(() -> hasRealChangeRow(rows),
                () -> "re-expanding lost the change rows it already had: " + childTexts(rows)),
                PATIENCE_SECONDS * 1000);

        assertEquals("re-expanding a row read its change set from the server again — the provider's cache, or "
                + "the expand listener's guard against a version it already holds, is not holding", 1,
                gateway.reads());
    }

    // ---------------------------------------------------------------------------------------------------------

    /** The gateway the view reads through, counting change-set reads and delegating everything else. */
    private static final class CountingHistory implements HistoryGateway {

        private final HistoryGateway real;
        private final AtomicInteger changeSetReads = new AtomicInteger();

        CountingHistory(HistoryGateway real) {
            this.real = real;
        }

        int reads() {
            return changeSetReads.get();
        }

        @Override
        public List<AbstractOperation> changesBetween(String projectId, VersionId from, VersionId to) {
            changeSetReads.incrementAndGet();
            return real.changesBetween(projectId, from, to);
        }

        @Override
        public List<HistoryEntry> history(String projectId, String branch) {
            return real.history(projectId, branch);
        }

        @Override
        public List<String> branches(String projectId) {
            return real.branches(projectId);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return real.headOf(projectId, branch);
        }

        @Override
        public void tag(String projectId, VersionId version, String name) {
            real.tag(projectId, version, name);
        }

        @Override
        public boolean removeTag(String projectId, String name) {
            return real.removeTag(projectId, name);
        }

        @Override
        public Map<String, VersionId> tags(String projectId) {
            return real.tags(projectId);
        }
    }

    /**
     * The tree-relative x of row 0's expander, found by clicking across the indent strip until the row opens,
     * then collapsing it again so the test starts from a known state.
     */
    private int expanderX(SWTBotTree rows) {
        int rowLeft = onUiThread((Result<Integer>) () -> tree.getItem(0).getBounds().x);
        for (int sweep = 1; sweep <= rowLeft + 2; sweep += 3) {
            final int x = sweep; // captured by the message below, so it has to be effectively final
            clickAt(x);
            for (int settle = 0; settle < 20; settle++) {
                onUiThread((VoidResult) () -> { });
                if (expanded()) {
                    // WAIT FOR THE READ TO LAND BEFORE FOLDING. Collapsing while the fetch is in flight races
                    // settle(), whose viewer.refresh(row) restores the row's expansion — so the fold appears to
                    // do nothing and the row never collapses. That is exactly how this test flaked on its
                    // second run ("could not collapse the row at x=19") after passing on its first; the timing
                    // decided it, which is the definition of the thing to remove rather than re-run.
                    bot.waitUntil(until(() -> hasRealChangeRow(rows),
                            () -> "the sweep expanded the row at x=" + x + " and its change package never "
                                    + "arrived: " + childTexts(rows)), PATIENCE_SECONDS * 1000);
                    clickAt(x); // fold it again: the tests below count from a collapsed row
                    bot.waitUntil(until(() -> !expanded(), () -> "could not collapse the row at x=" + x),
                            PATIENCE_SECONDS * 1000);
                    return x;
                }
            }
        }
        throw new AssertionError("no click in the indent strip (x=1.." + (rowLeft + 2) + ") expanded row 0; the "
                + "sibling test's note has the two offsets that were tried and missed");
    }

    private void clickAt(int treeX) {
        int y = onUiThread((Result<Integer>) () -> {
            TreeItem item = tree.getItem(0);
            return item.getBounds().y + item.getBounds().height / 2;
        });
        boolean posted = onUiThread((Result<Boolean>) () -> {
            org.eclipse.swt.graphics.Point at = tree.toDisplay(treeX, y);
            Display display = tree.getDisplay();
            return post(display, SWT.MouseMove, at.x, at.y, 0)
                    && post(display, SWT.MouseDown, at.x, at.y, 1)
                    && post(display, SWT.MouseUp, at.x, at.y, 1);
        });
        Assume.assumeTrue("the display refused to post a native mouse event — no XTest on this X server", posted);
    }

    private boolean expanded() {
        return onUiThread((Result<Boolean>) () -> tree.getItem(0).getExpanded());
    }

    private static boolean post(Display display, int type, int x, int y, int button) {
        Event event = new Event();
        event.type = type;
        event.x = x;
        event.y = y;
        if (button != 0) {
            event.button = button;
        }
        return display.post(event);
    }

    private static boolean hasRealChangeRow(SWTBotTree rows) {
        for (String child : childTexts(rows)) {
            if (!HistoryBrowserView.READING_CHANGES.equals(child)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> childTexts(SWTBotTree rows) {
        java.util.List<String> texts = new java.util.ArrayList<>();
        if (rows.getAllItems().length > 0) {
            for (SWTBotTreeItem child : rows.getAllItems()[0].getItems()) {
                texts.add(child.getText());
            }
        }
        return texts;
    }

    /** An in-process server, a shared model, two commits, and the browser bound — nothing left uncommitted. */
    private SWTBotTree aBoundHistoryBrowser() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession live = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        gateway = new CountingHistory(live.history());
        RepositorySession session = new RepositorySession(live.connection(), live.client(), live.repositories(),
                gateway, live.clientSession(), live.connectivity(), live.health());
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        String projectId = uniqueProjectId(workspace, "native-gestures");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));

        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        ModelElementId library = elementOfType(space.project(), "Library");
        SyncGateway sync = new ControllerSyncGateway(session.client(), space);
        String[] names = {projectId + " Library", "Renamed once", "Renamed twice"};
        for (int i = 1; i < names.length; i++) {
            space.record(new AttributeOperation(library, "name", names[i - 1], names[i]));
            new CommitViewModel(projectId, sync).commit("alice", names[i]);
        }
        assertTrue("nothing may be left uncommitted, or row 0 is the synthetic Local revision row",
                !space.hasPendingOperations());

        SWTBotView view = bot.viewById(HistoryBrowserView.ID);
        view.show();
        HistoryBrowserView browser = onUiThread((Result<HistoryBrowserView>) () ->
                (HistoryBrowserView) PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                        .getActivePage().findView(HistoryBrowserView.ID));
        onUiThread((VoidResult) () -> browser.showProject(node));
        SWTBotTree rows = showViewTree(HistoryBrowserView.ID);
        bot.waitUntil(until(() -> rows.getAllItems().length >= names.length,
                () -> "the version graph never arrived: " + rows.getAllItems().length + " rows"),
                PATIENCE_SECONDS * 1000);
        tree = rows.widget;
        onUiThread((VoidResult) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell().forceActive());
        return rows;
    }

    private static ModelElementId elementOfType(Project project, String type) {
        for (ModelElementId id : project.elementIds()) {
            if (type.equals(project.element(id).type())) {
                return id;
            }
        }
        throw new AssertionError("the fixture model has no " + type + " element to edit");
    }

    private static void provisionLocalModel(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName(projectId + " Library");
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

    private static DefaultCondition until(BooleanSupplier test, java.util.function.Supplier<String> failure) {
        return new DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure.get();
            }
        };
    }
}
