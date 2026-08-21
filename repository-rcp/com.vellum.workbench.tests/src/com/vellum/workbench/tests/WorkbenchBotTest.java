package com.vellum.workbench.tests;

import org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.exceptions.WidgetNotFoundException;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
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
 * <p>Requires a display; on headless CI run the Tycho build under {@code xvfb-run} (e.g. {@code xvfb-run mvn -Ptycho
 * verify}). The Tycho UI-test application launches the real Vellum product ({@code com.vellum.workbench.app.application}
 * with the product's {@code WorkbenchAdvisor}), so {@code postStartup()} runs and restores the SDK-backed
 * {@link com.humanfactor.emf.repository.clientkit.WorkspaceView} from the instance area before any test executes.
 * The workspace-backed scenario tests therefore find a loaded workspace and run (rather than skipping) — each still
 * guards with {@code Assume.assumeTrue(workspaceView().isLoaded())} so it degrades to a skip if a future harness ever
 * launches without the product advisor.
 *
 * <p><b>One shared context across the whole suite.</b> Every test in this bundle runs in one product JVM, and the
 * live views (Model Explorer / Model Repositories / History) register their session listeners on — and cache the
 * workspace of — the one {@link com.vellum.workbench.ui.session.WorkbenchContext} installed when they were created.
 * A sibling unit test that swaps that process-wide context out from under them ({@code WorkbenchSession.install}/
 * {@code reset}) would strand the open views on an abandoned context, so their bound workspace diverges from the one
 * the session hands out and their trees go empty. {@code WorkbenchContextTest} accordingly snapshots the ambient
 * context and restores it after each method rather than nulling it — keeping the live views bound to the single
 * shared context for the whole run.
 */
@RunWith(SWTBotJunit4ClassRunner.class)
public abstract class WorkbenchBotTest {

    protected static final String VELLUM_MENU = "Vellum";
    protected static final String MODELING_PERSPECTIVE = "Modeling";

    protected static SWTWorkbenchBot bot;

    @BeforeClass
    public static void openBot() {
        bot = new SWTWorkbenchBot();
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
}
