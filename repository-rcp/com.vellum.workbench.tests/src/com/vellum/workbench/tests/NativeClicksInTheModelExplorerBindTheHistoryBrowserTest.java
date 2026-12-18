package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;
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
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Test;

/**
 * A <b>native click</b> on a project in the Model Explorer binds the History Browser to that project.
 *
 * <h2>Why this gesture and not another</h2>
 * It is the one the whole display-thread thread of this session was about. {@code HistoryBrowserView.showFor}
 * carries the comment *"showFor runs for every selection that lands on a project, so a modal dialog would be
 * wrong"*, and the supersession it schedules is justified by *"clicking down a list of projects"*. Every test
 * that has ever driven that path called SWTBot's {@code select()}, which sets the selection and notifies —
 * so "a click lands on a project" was the one assumption underneath the comment, never checked.
 *
 * <p>{@link Display#post} makes it a measurement: the event goes to the X server, back through SWT's event
 * loop, is hit-tested by the {@code Tree}, and from there the workbench's selection service and the browser's
 * own listener do the rest. Nothing here calls {@code showProject}.
 *
 * <h2>Two projects, because one proves less</h2>
 * The browser may already be bound to whatever a previous class left selected, so a single click could pass
 * without changing anything. Two shared projects and two clicks make the second a genuine <b>selection
 * change</b>: bound to A, then bound to B, each after a real click on that row. The assertion reads
 * {@link HistoryBrowserView#boundProject()}, which is the view's own answer about what it is showing.
 *
 * <p>Each click is also checked for arrival first — the row must become the tree's selection — which is the
 * pattern that paid for itself two commits ago: it separates "the input never reached the widget" from "the
 * input arrived and meant something else", and those have different fixes.
 *
 * <p>Requires a display ({@code xvfb-run}); skipped, not failed, when the workspace is not loaded or the
 * display refuses to post native events.
 */
public final class NativeClicksInTheModelExplorerBindTheHistoryBrowserTest extends WorkbenchBotTest {

    private static final String MODEL_EXPLORER_ID = "com.vellum.workbench.ui.modelExplorer";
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
    public void clickingAProjectBindsTheBrowserAndClickingAnotherRebindsIt() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        RepositorySession session = connectAndPublish();
        String first = share(workspace, session, uniqueProjectId(workspace, "explorer-click-a"));
        String second = share(workspace, session, uniqueProjectId(workspace, "explorer-click-b"));

        bot.viewById(HistoryBrowserView.ID).show();          // created, so showFor has a viewer to render into
        HistoryBrowserView browser = historyBrowser();
        assertNotNull("the History Browser part must be open", browser);

        bot.viewById(MODEL_EXPLORER_ID).show();
        SWTBotTree explorer = showViewTree(MODEL_EXPLORER_ID);
        Tree tree = explorer.widget;
        onUiThread((VoidResult) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell().forceActive());

        clickRowFor(tree, first);
        bot.waitUntil(until(() -> first.equals(boundProjectId(browser)),
                () -> "a native click on '" + first + "' did not bind the browser to it: bound to "
                        + boundProjectId(browser)), PATIENCE_SECONDS * 1000);

        // The one that cannot pass by accident: the browser was already bound to `first`, so this is a change.
        assertNotEquals("the two fixtures must be different projects, or the rebind below proves nothing",
                first, second);
        clickRowFor(tree, second);
        bot.waitUntil(until(() -> second.equals(boundProjectId(browser)),
                () -> "a native click on '" + second + "' did not rebind the browser: bound to "
                        + boundProjectId(browser)), PATIENCE_SECONDS * 1000);
    }

    // ---------------------------------------------------------------------------------------------------------

    /**
     * Clicks the row whose label mentions {@code projectId}, and waits for the tree to agree it is selected.
     *
     * <p>The row's own text, not an expander: a click anywhere in the row selects it, which an earlier commit
     * measured. Selection is asserted before the consequence so that a miss cannot read as a defect in the
     * selection listener.
     *
     * <h3>The row is scrolled into view first, and the click is refused unless it will land on the tree</h3>
     * This used to compute the point from {@code item.getBounds()} as it stood. The Model Explorer lists projects
     * in workspace order with no sorter, so the two this test creates go to the bottom, and how far down that is
     * depends on how many classes ran first. Under Linux's run order this class runs third, near an empty
     * workspace, and passed. On Windows the classes ran alphabetically, this one about thirty-third, after classes
     * that create projects, and its rows were below the visible part of the tree. The two platforms then failed
     * differently, and neither failure named the cause.
     *
     * <p><b>Measured on Linux</b>, by padding the workspace with 60 projects ahead of this test's two. Unfixed,
     * {@code display.post} returned false and the class <b>skipped</b>, blaming a missing XTest that the server
     * did have; the three other native-input classes posted fine in the same run. A first fix that read the
     * bounds straight after {@code showItem} failed its own new check, because the row was still outside the
     * visible area: GTK applies the scroll on a later layout pass. Scrolling, waiting until the row is visible,
     * then clicking, passed. <b>Inferred, not observed:</b> that GTK refused because the point lay below the
     * screen, and that on Windows, which posts any point, the click landed on whatever lay there and the class
     * <b>timed out</b>. The Windows run's own message, "no real input is reaching the Model Explorer", with the
     * selection still on another class's project, is what that inference predicts.
     *
     * <p>The pointer is then checked before anything is pressed. Windows will not let a background process
     * take the foreground, so {@code forceActive()} can fail silently, and a native click then lands on
     * whatever window is in front: the developer's own editor or terminal. Waiting for SWT to report the tree
     * as the control under the pointer turns that case into a failure that says what is in the way, instead of a
     * click delivered to another application. That check now lives in {@link NativeInput}, shared with the three
     * other native-input classes.
     *
     * <h3>The row under the point is checked as the button is pressed</h3>
     * On GitHub's Linux runner the click on the second project failed twice in a row on one pull request, with the
     * selection still on the first project, the row clicked just before, while the same class passed on main and
     * on another branch in the same class order. Clicking the first project binds the History Browser, and the
     * Model Explorer may still be refreshing or scrolling then; a point measured on the second row before that
     * settles can lie on the first row when pressed. <b>Inferred, not observed</b>: the failure kept no record of
     * what lay under the point. So the row is found by its text, not a remembered index; it is measured until two
     * measurements agree; and {@link NativeInput#clickIfStillAimed} presses only if the row at the point is still
     * the one wanted, in the same turn of the event loop, measuring again otherwise. A failure now says which row
     * lay where.
     */
    private void clickRowFor(Tree tree, String projectId) {
        String what = "the Model Explorer row for '" + projectId + "'";
        assertNotNull("no Model Explorer row mentions '" + projectId + "': rows are " + rowTexts(tree),
                onUiThread((Result<TreeItem>) () -> rowFor(tree, projectId)));

        org.eclipse.swt.graphics.Point[] clicked = {null};
        for (int attempt = 1; ; attempt++) {
            org.eclipse.swt.graphics.Point aim = aimAt(tree, projectId);
            clicked[0] = aim;
            org.eclipse.swt.graphics.Point at =
                    onUiThread((Result<org.eclipse.swt.graphics.Point>) () -> tree.toDisplay(aim.x, aim.y));
            if (NativeInput.clickIfStillAimed(tree, at, what, () -> isRowAt(tree, aim, projectId))) {
                break;
            }
            assertTrue("the row for '" + projectId + "' kept moving away from where it was measured, " + attempt
                    + " times, before the click could press it: " + rowsAt(tree, aim), attempt < 5);
        }

        bot.waitUntil(until(() -> onUiThread((Result<Boolean>) () -> tree.getSelectionCount() == 1
                        && tree.getSelection()[0].getText().contains(projectId)),
                () -> "a native click did not select the row for '" + projectId + "', so no real input is "
                        + "reaching the Model Explorer: selection is "
                        + onUiThread((Result<String>) () -> tree.getSelectionCount() == 0 ? "empty"
                                : tree.getSelection()[0].getText())
                        + "; clicked " + rowsAt(tree, clicked[0])), PATIENCE_SECONDS * 1000);
    }

    /**
     * Scrolls the row for {@code projectId} to the top and returns the point to click it at, in tree coordinates,
     * once two measurements half a second apart agree and the row is the one at that point.
     *
     * <p>The row is found by its text each time, never by a remembered index or item: a refresh of the Model
     * Explorer can reorder or replace its rows. Scrolling happens in one turn of the event loop and measuring in
     * later ones, because GTK applies a scroll on its next layout pass (measured: bounds read in the same runnable
     * are the pre-scroll ones). Two agreeing measurements let a scroll or refresh that is still being applied finish
     * first.
     */
    private org.eclipse.swt.graphics.Point aimAt(Tree tree, String projectId) {
        onUiThread((VoidResult) () -> {
            TreeItem row = rowFor(tree, projectId);
            if (row != null) {
                tree.setTopItem(row);
            }
        });
        org.eclipse.swt.graphics.Point[] last = {null};
        bot.waitUntil(until(() -> {
                    org.eclipse.swt.graphics.Point now = onUiThread((Result<org.eclipse.swt.graphics.Point>) () -> {
                        TreeItem row = rowFor(tree, projectId);
                        org.eclipse.swt.graphics.Point centre = row == null ? null : rowCentreIfVisible(tree, row);
                        return centre != null && tree.getItem(centre) == row ? centre : null;
                    });
                    boolean steady = now != null && now.equals(last[0]);
                    last[0] = now;
                    return steady;
                },
                () -> "the row for '" + projectId + "' is not steadily the row at a visible point of the Model "
                        + "Explorer after scrolling to it, so a click would land on something else: "
                        + rowsAt(tree, last[0])), 5_000);
        return last[0];
    }

    private static TreeItem rowFor(Tree tree, String projectId) {
        for (TreeItem item : tree.getItems()) {
            if (item.getText().contains(projectId)) {
                return item;
            }
        }
        return null;
    }

    private static boolean isRowAt(Tree tree, org.eclipse.swt.graphics.Point aim, String projectId) {
        TreeItem under = tree.getItem(aim);
        return under != null && under.getText().contains(projectId);
    }

    /** For a failure: the row at {@code aim}, if any, the visible area, the scrollbars, and the rows. */
    private static String rowsAt(Tree tree, org.eclipse.swt.graphics.Point aim) {
        return onUiThread((Result<String>) () -> {
            TreeItem under = aim == null ? null : tree.getItem(aim);
            return "at " + aim + " is " + (under == null ? "no row" : "'" + under.getText() + "'")
                    + ", visible area " + tree.getClientArea() + ", " + scrollbars(tree);
        }) + "; " + rowTexts(tree);
    }

    /** Whether each scrollbar shows, and its size, as SWT reports them; on the UI thread. */
    private static String scrollbars(Tree tree) {
        org.eclipse.swt.widgets.ScrollBar across = tree.getHorizontalBar();
        org.eclipse.swt.widgets.ScrollBar down = tree.getVerticalBar();
        return "horizontal bar " + (across == null ? "none" : across.isVisible() + " " + across.getSize())
                + ", vertical bar " + (down == null ? "none" : down.isVisible() + " " + down.getSize());
    }

    /**
     * How far GTK's overlay scrollbars reach into a control's client area. {@code getClientArea()} still counts that
     * strip as visible, and the bar is drawn thin (6 px here) until the pointer enters the control; then it swells
     * (to 15 px under xvfb, when the pointer comes near it) and takes the click. That was measured: in the class order GitHub's runner used, earlier
     * tests left enough wide rows for a horizontal bar to appear, the second row sat at y 376 of a 387 px tree, and
     * its click landed on the bar, so the first row stayed selected.
     */
    private static final int OVERLAY_SCROLLBAR = 16;

    /**
     * The point a click on {@code item} should land on, in tree coordinates, or null while it is not visible.
     * It is the row's middle, moved up if need be to keep it clear of the overlay scrollbars' strip; a row with no
     * pixel above that strip is not visible. {@code clickRowFor} scrolls the row to the top, so that only happens to
     * the last rows of a list that cannot scroll further.
     */
    private static org.eclipse.swt.graphics.Point rowCentreIfVisible(Tree tree, TreeItem item) {
        return onUiThread((Result<org.eclipse.swt.graphics.Point>) () -> {
            org.eclipse.swt.graphics.Rectangle row = item.getBounds();
            org.eclipse.swt.graphics.Rectangle area = tree.getClientArea();
            int x = row.x + Math.min(20, row.width / 2);
            int y = Math.min(row.y + row.height / 2, area.y + area.height - OVERLAY_SCROLLBAR - 1);
            boolean inRow = y > row.y;
            boolean clear = x < area.x + area.width - OVERLAY_SCROLLBAR;
            return inRow && clear && area.contains(x, y) ? new org.eclipse.swt.graphics.Point(x, y) : null;
        });
    }

    private static String boundProjectId(HistoryBrowserView browser) {
        return onUiThread((Result<String>) () -> {
            ProjectSpaceView bound = browser.boundProject();
            return bound == null ? null : bound.projectId();
        });
    }

    private static HistoryBrowserView historyBrowser() {
        return onUiThread((Result<HistoryBrowserView>) () ->
                (HistoryBrowserView) PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                        .getActivePage().findView(HistoryBrowserView.ID));
    }

    private static java.util.List<String> rowTexts(Tree tree) {
        return onUiThread((Result<java.util.List<String>>) () -> {
            java.util.List<String> texts = new java.util.ArrayList<>();
            for (TreeItem item : tree.getItems()) {
                texts.add(item.getText());
            }
            return texts;
        });
    }

    private RepositorySession connectAndPublish() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withWorkerThreads(16).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));
        return session;
    }

    /** A shared project, so the browser has server history to bind rather than nothing to show. */
    private String share(WorkspaceView workspace, RepositorySession session, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(projectId + ".xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName(projectId + " Library");
        resource.getContents().add(library);
        Project project = mapper.toStructuredProject(resource, "Extended Library", EXTLibraryPackage.eNS_URI);
        workspace.createLocal(projectId, projectId, project);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        onUiThread((VoidResult) () -> ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        return projectId;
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
