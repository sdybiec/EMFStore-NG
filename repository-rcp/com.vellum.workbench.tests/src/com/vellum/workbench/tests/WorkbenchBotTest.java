package com.vellum.workbench.tests;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.URIUtil;
import org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.exceptions.WidgetNotFoundException;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.runner.RunWith;

/**
 * Shared SWTBot harness for the Vellum Workbench UI tests (M11; drill-down {@code vellum-rcp-packaging-and-tests.md}
 * §5, §6). Each concrete test drives the launched product from a non-UI thread through a {@link SWTWorkbenchBot}.
 * Subclasses inherit the runner and the per-class bot lifecycle; those that need a specific perspective activate it
 * in their own {@code @BeforeClass} (the harness starts in the default Modeling perspective, disconnected — no server
 * session until a test connects).
 *
 * <p>Requires a display; on headless CI run the Tycho build under {@code xvfb-run}.
 *
 * <p><b>Live-UI bootstrap (opt-in).</b> The PDE JUnit UI-test application opens the workbench with its own advisor, so
 * the Vellum {@code WorkbenchAdvisor.postStartup()} — which restores the SDK-backed {@link WorkspaceView} from the
 * instance area and publishes it to {@link WorkbenchSession} — never runs. Many tests gate on
 * {@code workspaceView().isLoaded()} and skip in the bare harness. Passing {@code -Dvellum.uitests.live=true} makes this
 * harness reproduce that one step of {@code postStartup()} (restore a {@link WorkspaceView} rooted at the instance area,
 * install it) and open the product's Modeling perspective + views, so the workspace-backed tests run instead of
 * skipping. It is OFF by default, so the ordinary CI build behaves exactly as before (those tests skip and the build is
 * green).
 *
 * <p><b>Known limitation — run the live tests one class at a time.</b> With the flag on, each workspace-backed test
 * passes <em>in isolation</em> (e.g. {@code mvn -Ptycho verify -Dvellum.uitests.live=true -Dtest=OpenModelScenarioTest
 * -DfailIfNoTests=false}), but running the whole live set together in one product JVM does not yet go green: the later
 * tests time out because the Model Explorer / Model Repositories / History views stop reflecting the workspace.
 *
 * <p>The precise, verified cause (via reflective diagnostics on the failing runs): the Model Explorer's bound {@code
 * model} field is a <em>different, empty</em> {@link WorkspaceView} instance from the one the session hands out
 * ({@code viewModelSame=false, viewModelProjects=0} while {@code WorkbenchSession.workspaceView()} has ~N projects), so
 * its {@code StackLayout} shows the empty-state pane and SWTBot never finds a visible tree. Two {@code WorkspaceView}
 * instances for the same instance area come to exist and the view latches onto the abandoned one. Ruled out as fixes
 * (each verified not to change the failure): raising the SWTBot timeout to 20s; force-closing stray/modal shells;
 * a per-test fresh-workspace + session reset; re-publishing the current workspace to re-fire the session listeners
 * ({@code setWorkspaceView} <em>does</em> notify — {@code WorkbenchContext.setWorkspaceView} calls its listeners); and
 * making {@code WorkbenchAdvisor.postStartup} idempotent so it cannot clobber an already-loaded workspace. The visible
 * view simply does not rebind onto the current workspace, which points at a view-lifecycle interaction across
 * {@code bot.resetWorkbench()} boundaries that needs interactive RCP debugging to resolve — tracked as follow-up.
 */
@RunWith(SWTBotJunit4ClassRunner.class)
public abstract class WorkbenchBotTest {

    protected static final String VELLUM_MENU = "Vellum";
    protected static final String MODELING_PERSPECTIVE = "Modeling";

    protected static SWTWorkbenchBot bot;

    /** The product's default perspective; the one the failing model/scenario tests expect their views to live in. */
    private static final String MODELING_PERSPECTIVE_ID = "com.vellum.workbench.app.perspective.modeling";

    /** The product views the SWTBot tests look up by id; the harness opens them so those lookups resolve. */
    private static final String[] PRODUCT_VIEWS = {
        "com.vellum.workbench.ui.modelExplorer",
        "com.vellum.workbench.ui.modelRepositories",
        "com.vellum.workbench.ui.historyBrowser",
        "com.vellum.workbench.ui.permissions",
    };

    /** System property that opts into the live-UI bootstrap (load a workspace + open product views). Off by default. */
    private static final boolean LIVE_UI = Boolean.getBoolean("vellum.uitests.live");

    @BeforeClass
    public static void openBot() {
        bot = new SWTWorkbenchBot();
        if (LIVE_UI) {
            ensureWorkspaceLoaded();
            ensureModelingPerspective();
        }
    }

    /**
     * Show {@code viewId} and return its tree once the tree is actually findable. The Model Explorer / History views
     * wrap their {@link org.eclipse.jface.viewers.TreeViewer} in a {@code StackLayout} whose non-top control is
     * {@code setVisible(false)} — so while the workspace is empty (the empty-state pane is on top) or a
     * project-driven refresh is still pending on the UI thread, SWTBot cannot find the (invisible) Tree. Callers create
     * their project/connect first, then use this to wait out that race instead of calling {@code view.bot().tree()}
     * directly and losing to it.
     */
    protected static SWTBotTree showViewTree(String viewId) {
        SWTBotView view = bot.viewById(viewId);
        view.show();
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                try {
                    view.bot().tree();
                    return true;
                } catch (WidgetNotFoundException notYet) {
                    return false;
                }
            }

            @Override
            public String getFailureMessage() {
                return "no Tree became visible in view '" + viewId + "' (empty-state pane still on top?)";
            }
        });
        return view.bot().tree();
    }

    @AfterClass
    public static void resetBot() {
        if (bot != null) {
            bot.resetWorkbench(); // close stray shells/editors and return to a clean state for the next class
            bot = null;
        }
    }

    /**
     * Restore and install a {@link WorkspaceView} if the harness has none loaded — the one piece of the product's
     * {@code WorkbenchAdvisor.postStartup()} the PDE UI-test application does not perform. Mirrors it exactly:
     * {@code WorkspaceView.atRoot(instanceArea).restore()} then {@link WorkbenchSession#setWorkspaceView}. Best-effort:
     * any failure leaves the workspace unloaded, so gated tests fall back to skipping rather than failing.
     */
    private static void ensureWorkspaceLoaded() {
        try {
            WorkspaceView existing = WorkbenchSession.workspaceView();
            if (existing != null && existing.isLoaded()) {
                return;
            }
            WorkspaceView model = WorkspaceView.atRoot(instanceAreaRoot());
            model.restore();
            WorkbenchSession.setWorkspaceView(model);
        } catch (RuntimeException bootstrapFailed) {
            // Leave the workspace unloaded; isLoaded()-gated tests skip, exactly as before this bootstrap existed.
        }
    }

    /**
     * Bring up the Modeling perspective so the product's views (notably the Model Explorer) exist for SWTBot to find.
     * The PDE UI-test application opens a bare workbench whose default perspective is not the product's, so tests that
     * look up {@code bot.viewById(MODEL_EXPLORER_ID)} would otherwise fail with WidgetNotFound. Best-effort and
     * idempotent; tests that need another perspective still switch to it in their own {@code @BeforeClass}.
     */
    private static void ensureModelingPerspective() {
        try {
            UIThreadRunnable.syncExec((VoidResult) () -> {
                IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
                if (window == null) {
                    return;
                }
                try {
                    PlatformUI.getWorkbench().showPerspective(MODELING_PERSPECTIVE_ID, window);
                } catch (org.eclipse.ui.WorkbenchException perspectiveUnavailable) {
                    return; // no product perspective in this runtime; leave the default and let tests surface it
                }
                IWorkbenchPage page = window.getActivePage();
                if (page == null) {
                    return;
                }
                // Materialize the product views by id so SWTBot's viewById(...) lookups resolve deterministically —
                // showView is more reliable than relying on the perspective factory's initial layout under the bot.
                for (String viewId : PRODUCT_VIEWS) {
                    try {
                        page.showView(viewId);
                    } catch (org.eclipse.ui.PartInitException viewUnavailable) {
                        // skip a view this runtime can't open; the test that needs it will report a precise failure
                    }
                }
            });
        } catch (RuntimeException perspectiveSetupFailed) {
            // Best-effort: leave whatever perspective is active; gated tests then surface their own failures.
        }
    }

    /** The Eclipse instance area (the workbench's workspace root), same resolution as {@code WorkbenchAdvisor}. */
    private static Path instanceAreaRoot() {
        var location = Platform.getInstanceLocation();
        if (location != null && location.getURL() != null) {
            try {
                File file = URIUtil.toFile(URIUtil.toURI(location.getURL()));
                if (file != null) {
                    return file.toPath();
                }
            } catch (URISyntaxException malformed) {
                // fall through to the user-home default
            }
        }
        return Paths.get(System.getProperty("user.home"), ".vellum-workbench", "workspace");
    }
}
