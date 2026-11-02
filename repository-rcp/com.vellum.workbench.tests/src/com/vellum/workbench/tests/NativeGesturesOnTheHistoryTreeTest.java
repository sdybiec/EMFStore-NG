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
 * <h2>Click to select, arrow keys to expand</h2>
 * Both are native input and neither needs geometry. The expander arrow does: clicking it was how this test and
 * a sibling drove expansion, and three repeat runs of the unchanged suite failed <b>one in three</b> on it —
 * {@link #expandWithTheKeyboard} records the numbers. The sibling test existed only to prove a click on the
 * arrow reaches the fetch, so it is deleted and that claim is now this test's first expansion, made with a key
 * the toolkit maps to expansion rather than a pixel nobody can locate twice.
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
        selectRowZero();

        expandWithTheKeyboard(SWT.ARROW_RIGHT);
        bot.waitUntil(until(this::expanded, () -> "the right arrow did not expand the selected row"),
                PATIENCE_SECONDS * 1000);
        bot.waitUntil(until(() -> hasRealChangeRow(rows),
                () -> "expanding the row never rendered its change rows: " + childTexts(rows)),
                PATIENCE_SECONDS * 1000);
        assertEquals("expanding the row should have read its change set exactly once", 1, gateway.reads());

        expandWithTheKeyboard(SWT.ARROW_LEFT);
        bot.waitUntil(until(() -> !expanded(), () -> "the left arrow did not collapse the row"),
                PATIENCE_SECONDS * 1000);

        expandWithTheKeyboard(SWT.ARROW_RIGHT);
        bot.waitUntil(until(this::expanded, () -> "the row did not re-expand"), PATIENCE_SECONDS * 1000);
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
     * Selects row 0 with a <b>native click</b>, which is the one mouse gesture on this tree that is reliable.
     *
     * <p>A click anywhere in a row selects it; the row's own bounds are known exactly, and no offset has to be
     * guessed. What is NOT reliable is the expander arrow — see {@link #expandWithTheKeyboard}.
     */
    private void selectRowZero() {
        int[] at = onUiThread((Result<int[]>) () -> {
            TreeItem item = tree.getItem(0);
            int x = item.getBounds().x + Math.min(20, Math.max(2, item.getBounds().width / 2));
            int y = item.getBounds().y + item.getBounds().height / 2;
            org.eclipse.swt.graphics.Point screen = tree.toDisplay(x, y);
            return new int[] {screen.x, screen.y};
        });
        boolean posted = onUiThread((Result<Boolean>) () -> {
            Display display = tree.getDisplay();
            return post(display, SWT.MouseMove, at[0], at[1], 0)
                    && post(display, SWT.MouseDown, at[0], at[1], 1)
                    && post(display, SWT.MouseUp, at[0], at[1], 1);
        });
        Assume.assumeTrue("the display refused to post a native mouse event — no XTest on this X server", posted);
        bot.waitUntil(until(() -> onUiThread((Result<Boolean>) () -> tree.getSelectionCount() == 1
                        && tree.getSelection()[0] == tree.getItem(0)),
                () -> "a native click did not select row 0, so no real input is reaching this tree"),
                PATIENCE_SECONDS * 1000);
    }

    /**
     * Expands or collapses the selected row with a <b>native arrow key</b>, which is what replaced clicking the
     * expander.
     *
     * <h2>Why not the expander, which this test used to click</h2>
     * Because the arrow is not reliably anywhere. The first version computed its position as
     * {@code bounds.x - itemHeight / 2} and missed; a sweep across the indent strip then worked and was
     * committed — and three repeat runs of the unchanged suite failed <b>one in three</b>, with the row's own
     * geometry differing between product launches ({@code bounds.x} 21 then 24, item height 16 then 23) and, in
     * the failing launch, <em>no</em> offset from 1 to 25 expanding the row at all. The row was selected
     * throughout, so input was arriving; the arrow simply was not where any arithmetic put it.
     *
     * <p>{@code SWT.ARROW_RIGHT} and {@code SWT.ARROW_LEFT} are GTK's own expand and collapse bindings for a
     * selected tree row. They are native input, they are the gesture a keyboard user makes, and they need no
     * geometry — which is why they are deterministic where the sweep was lucky. The expander-click test that
     * depended on that sweep is deleted with this change; its claim is this test's first expansion.
     */
    private void expandWithTheKeyboard(int keyCode) {
        boolean posted = onUiThread((Result<Boolean>) () -> {
            Display display = tree.getDisplay();
            Event down = new Event();
            down.type = SWT.KeyDown;
            down.keyCode = keyCode;
            Event up = new Event();
            up.type = SWT.KeyUp;
            up.keyCode = keyCode;
            return display.post(down) && display.post(up);
        });
        Assume.assumeTrue("the display refused to post a native key event — no XTest on this X server", posted);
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
