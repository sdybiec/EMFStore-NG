package com.vellum.workbench.tests;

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
import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.function.BooleanSupplier;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * A <b>native mouse click</b> on a version row's expander ends in that version's change package being read and
 * rendered — the last link in the chain, and the one every other test had to argue for.
 *
 * <h2>Why this is not the same test as the others</h2>
 * The fetch trigger committed with this test's predecessor is an {@code SWT.Expand} listener, and every
 * expansion in the suite so far has been {@code SWTBotTreeItem.expand()}: SWTBot sets the item expanded and
 * <em>notifies</em> the event. That is the same event a click sends, so the chain was exercised — but "a click
 * sends it" was an argument from SWT's dispatch, not a measurement, and three commits in a row said so in their
 * own "not verified" sections. This closes that.
 *
 * <p>{@link Display#post} generates a <b>low-level system event</b>: it goes to the window system (XTest under
 * {@code xvfb}), comes back through SWT's event loop, and is hit-tested by the {@code Tree} itself — so the
 * expander arrow has to actually be where the click lands, and the toolkit decides what the click means. Nothing
 * in this test tells the tree to expand anything.
 *
 * <h2>What it asserts, in order, so a failure says which link broke</h2>
 * <ol>
 *   <li>the display <b>accepts</b> the posted events — {@code post} returning false means this environment has
 *       no XTest, and the test skips rather than failing, because that is the machine's answer and not the
 *       code's;</li>
 *   <li>the pointer is <b>over the tree</b> — {@code getCursorControl} is SWT's own answer, so a layout or
 *       stacking mistake fails on its own terms rather than looking like a defect in the tree;</li>
 *   <li>one click <b>selects</b> the row — the claim the first attempt never made, and the one that separates
 *       "no real input reaches this widget" from "the gesture meant something else";</li>
 *   <li>a click on the <b>expander</b> expands it — the toolkit decides what the input means, and nothing here
 *       tells the tree to expand;</li>
 *   <li>the row shows a <b>real change row</b> rather than {@link HistoryBrowserView#READING_CHANGES} — the
 *       fetch ran, landed and rendered.</li>
 * </ol>
 *
 * <h2>Two gestures that do not work, measured so nobody repeats them</h2>
 * <b>A double-click on the row does not toggle expansion here.</b> GTK activates a row on double-click and
 * activating a parent row is documented to toggle it; posted as two native click pairs, the row selected and
 * stayed collapsed. That attempt is why the single click below asserts <em>selection</em> — it is what proved
 * native input reaches this widget at all, and it turned "the click missed" into "the gesture meant something
 * else".
 *
 * <p><b>And the expander is not where the item's bounds suggest.</b> An earlier run computed it as
 * {@code bounds.x - itemHeight / 2} — tree-relative (13, 12) — and the row never expanded. SWT exposes no
 * indent API, so rather than hardcode a second guess this walks the strip left of the row's own bounds and
 * stops at the first offset that expands it. The geometry is <b>derived at runtime</b>, which is also what
 * keeps this from breaking under a different theme or DPI, and the sweep is cheap: the offsets that miss the
 * arrow merely select the row.
 *
 * <p>The fixture leaves <b>no uncommitted edit</b>, so there is no synthetic Local revision row: every row in
 * the tree is a version, and the row clicked is a version whose change package only a server read can supply.
 * That is the trap the counters found in {@code HistoryTreePrototypeTest}, avoided here by construction.
 *
 * <p>Requires a display ({@code xvfb-run}); skipped, not failed, when the workspace is not loaded or the display
 * refuses to post native events.
 */
public final class ANativeClickOnTheExpanderReadsTheChangePackageTest extends WorkbenchBotTest {

    private static final long PATIENCE_SECONDS = 30;

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void clickingTheExpanderOfAVersionRowReadsItsChangePackage() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        SWTBotTree rows = aBoundHistoryBrowser(workspace);
        Tree tree = rows.widget; // public final on AbstractSWTBot: the real widget behind the bot
        onUiThread((VoidResult) () -> {
            PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell().forceActive();
        });

        // THE ROW'S OWN BOUNDS, not the expander arrow. A previous run aimed at the arrow — tree-relative
        // (13, 12), computed from the item's bounds and the item height, since GTK exposes no indent API — and
        // the row never expanded. Pixel-hunting a glyph is not what this test is about, and GTK gives a better
        // gesture: double-clicking a parent row activates it, which toggles expansion. The item's own bounds
        // are known exactly, so the only thing being tested is the toolkit's reading of real input.
        Aim target = onUiThread((Result<Aim>) () -> {
            TreeItem item = tree.getItem(0);
            Rectangle bounds = item.getBounds();
            int x = bounds.x + bounds.width / 2;
            int y = bounds.y + bounds.height / 2;
            org.eclipse.swt.graphics.Point onScreen = tree.toDisplay(x, y);
            return new Aim(onScreen.x, onScreen.y, x, y, item.getText());
        });

        // 1. The pointer goes where we think the row is. getCursorControl() is SWT's own answer about what is
        //    under it, so a layout or stacking mistake fails here with its own message instead of looking like
        //    a defect in the tree.
        boolean moved = onUiThread((Result<Boolean>) () ->
                post(tree.getDisplay(), SWT.MouseMove, target.screenX(), target.screenY(), 0));
        Assume.assumeTrue("the display refused to post a native mouse event, so this machine cannot answer the "
                + "question — XTest is missing from the X server, not something the code can fix", moved);
        bot.waitUntil(until(() -> tree == onUiThread((Result<Object>) () -> tree.getDisplay().getCursorControl()),
                () -> "the pointer is not over the history tree: it is over "
                        + onUiThread((Result<String>) () -> String.valueOf(tree.getDisplay().getCursorControl()))
                        + ", aimed at tree-relative (" + target.treeX() + ", " + target.treeY() + ") = screen ("
                        + target.screenX() + ", " + target.screenY() + ")"), PATIENCE_SECONDS * 1000);

        // 2. One click, and the row must become selected. This is the claim the earlier runs never made and
        //    could not distinguish from a miss: it proves native input reaches this widget at all. The wait
        //    also separates this click from the pair below by more than any double-click threshold.
        onUiThread((VoidResult) () -> {
            post(tree.getDisplay(), SWT.MouseDown, target.screenX(), target.screenY(), 1);
            post(tree.getDisplay(), SWT.MouseUp, target.screenX(), target.screenY(), 1);
        });
        bot.waitUntil(until(() -> onUiThread((Result<Boolean>) () -> tree.getSelectionCount() == 1
                        && tree.getSelection()[0] == tree.getItem(0)),
                () -> "a native click on the row did not select it, so no real input is reaching this tree: "
                        + onUiThread((Result<Integer>) tree::getSelectionCount) + " rows selected"),
                PATIENCE_SECONDS * 1000);

        // 3. The expander. Walk the indent strip left of the row's own bounds and stop at the first offset
        //    that expands the row; a miss just selects it, so the sweep costs nothing but clicks. This is a
        //    sweep rather than a formula because SWT exposes no indent API and two computed guesses missed —
        //    see the class note. Clicks demonstrably land (step 2), which is what makes this a measurement of
        //    WHERE the arrow is rather than whether input arrives.
        int rowLeft = onUiThread((Result<Integer>) () -> tree.getItem(0).getBounds().x);
        java.util.List<String> tried = new java.util.ArrayList<>();
        boolean expanded = false;
        for (int x = 1; x <= rowLeft + 2 && !expanded; x += 3) {
            int at = x;
            onUiThread((VoidResult) () -> {
                org.eclipse.swt.graphics.Point p = tree.toDisplay(at, target.treeY());
                post(tree.getDisplay(), SWT.MouseMove, p.x, p.y, 0);
                post(tree.getDisplay(), SWT.MouseDown, p.x, p.y, 1);
                post(tree.getDisplay(), SWT.MouseUp, p.x, p.y, 1);
            });
            for (int settle = 0; settle < 20 && !expanded; settle++) {
                onUiThread((VoidResult) () -> { });
                expanded = onUiThread((Result<Boolean>) () -> tree.getItem(0).getExpanded());
            }
            tried.add(at + (expanded ? "=EXPANDED" : ""));
        }
        assertTrue("no click anywhere in the indent strip expanded the row. The row's own bounds start at x="
                + rowLeft + ", the item height is "
                + onUiThread((Result<Integer>) tree::getItemHeight) + ", and these tree-relative x offsets were "
                + "clicked at y=" + target.treeY() + ": " + tried
                + ".\n  The row IS selected by a native click, so input arrives; what no gesture has managed is "
                + "expansion.", expanded);

        // 4. And the fetch followed the gesture.
        bot.waitUntil(until(() -> hasRealChangeRow(rows),
                () -> "the row expanded under a real double-click and its change package never arrived: "
                        + "children " + childTexts(rows)), PATIENCE_SECONDS * 1000);
    }

    // ---------------------------------------------------------------------------------------------------------

    /** Screen coordinates to click, with the tree-relative ones and the row's label kept for the message. */
    private record Aim(int screenX, int screenY, int treeX, int treeY, String label) {
    }

    /** One low-level system event; false means the platform will not synthesize input on this machine. */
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

    private static boolean hasRealChangeRow(SWTBotTree tree) {
        for (String child : childTexts(tree)) {
            if (!HistoryBrowserView.READING_CHANGES.equals(child)) {
                return true;
            }
        }
        return false;
    }

    private static java.util.List<String> childTexts(SWTBotTree tree) {
        java.util.List<String> texts = new java.util.ArrayList<>();
        if (tree.getAllItems().length > 0) {
            for (org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem child : tree.getAllItems()[0].getItems()) {
                texts.add(child.getText());
            }
        }
        return texts;
    }

    /**
     * An in-process server, a shared model, two commits and the History Browser bound to it — with nothing
     * uncommitted, so every row is a version.
     */
    private SWTBotTree aBoundHistoryBrowser(WorkspaceView workspace) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        String projectId = uniqueProjectId(workspace, "expander-click");
        provisionLocalModel(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));

        ProjectSpace space = workspace.project(projectId).orElseThrow().open();
        ModelElementId library = elementOfType(space.project(), "Library");
        assertTrue("the shared model must have a Library element to edit", library != null);
        SyncGateway sync = new ControllerSyncGateway(session.client(), space);
        String[] names = {projectId + " Library", "Renamed once", "Renamed twice"};
        for (int i = 1; i < names.length; i++) {
            space.record(new AttributeOperation(library, "name", names[i - 1], names[i]));
            new CommitViewModel(projectId, sync).commit("alice", names[i]);
        }
        assertTrue("nothing may be left uncommitted, or the first row is the synthetic Local revision row",
                !space.hasPendingOperations());

        SWTBotView view = bot.viewById(HistoryBrowserView.ID);
        view.show();
        HistoryBrowserView browser = onUiThread((Result<HistoryBrowserView>) () ->
                (HistoryBrowserView) PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                        .getActivePage().findView(HistoryBrowserView.ID));
        onUiThread((VoidResult) () -> browser.showProject(node));
        SWTBotTree tree = showViewTree(HistoryBrowserView.ID);
        bot.waitUntil(until(() -> tree.getAllItems().length >= names.length,
                () -> "the version graph never arrived: " + tree.getAllItems().length + " rows"),
                PATIENCE_SECONDS * 1000);
        return tree;
    }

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
