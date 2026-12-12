package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;

import org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.exceptions.WidgetNotFoundException;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
import org.eclipse.swtbot.swt.finder.results.BoolResult;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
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

    /**
     * Runs {@code body} on the UI thread and lets a failure inside it fail the test.
     *
     * <h2>Why this exists, which is that assertions inside syncExec do nothing</h2>
     * An assertion that fails inside {@code UIThreadRunnable.syncExec} does not fail the test. SWTBot hands the
     * body to {@code Display.syncExec}, and the Eclipse workbench installs a {@code Display} runtime-exception
     * handler that <em>logs</em> — deliberately, so that one bad listener cannot kill the UI. The body runs, the
     * {@code AssertionError} is written to the log, and JUnit is never told.
     *
     * <p>Measured, not deduced: {@code assertTrue(msg, false)} placed inside a {@code syncExec} in this bundle ran
     * and its test still reported green. The two guards added with the command-boundary work were written that way
     * first, and reverting the production code they were meant to protect left both of them passing.
     *
     * <p>So the failure is caught on the UI thread, where nothing can lose it, and rethrown on the calling thread,
     * where JUnit is watching. {@code Error} and {@code RuntimeException} are rethrown as themselves so an
     * {@code AssertionError} still reads as an assertion failure rather than as something wrapped.
     *
     * <p>The alternative — compute a value on the UI thread and assert outside — also works, and is better when the
     * test naturally has one fact to check. This exists for the many that do not: a scenario driving a dozen
     * widgets and asserting as it goes should not have to turn itself inside out to be able to fail.
     */
    protected static void onUiThread(VoidResult body) {
        Throwable[] thrown = new Throwable[1];
        UIThreadRunnable.syncExec(() -> {
            try {
                body.run();
            } catch (Throwable failure) {
                thrown[0] = failure;
            }
        });
        if (thrown[0] instanceof Error error) {
            throw error;
        }
        if (thrown[0] instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (thrown[0] != null) {
            throw new AssertionError("failed on the UI thread", thrown[0]);
        }
    }

    /** {@code BoolResult} counterpart; SWTBot's boolean result is its own interface, not a {@code Result<Boolean>}. */
    protected static boolean onUiThread(BoolResult body) {
        boolean[] value = new boolean[1];
        onUiThread((VoidResult) () -> value[0] = body.run());
        return value[0];
    }

    /**
     * The {@link Result}-returning counterpart, for a body that computes something the test then checks.
     *
     * <p>Same hazard, slightly different symptom: {@code syncExec(Result)} collects into a list and returns
     * {@code get(0)}, so a body that threw surfaces as an {@code IndexOutOfBoundsException} on the caller thread —
     * a failure, but one that says nothing about what actually went wrong.
     */
    protected static <T> T onUiThread(Result<T> body) {
        Object[] value = new Object[1];
        onUiThread((VoidResult) () -> value[0] = body.run());
        @SuppressWarnings("unchecked")
        T result = (T) value[0];
        return result;
    }

    /**
     * Reads {@code space}'s project on the thread its model belongs to: inline for a neutral space, the display thread
     * for a live one (the shared-model work's slice 2b; {@code ProjectSpace#useModelThread}). A test runs on SWTBot's
     * own thread, so a helper that reads a live space directly is the race the product no longer makes, and the
     * threading audit counted 95 breaches from this bundle's helpers before they went through here.
     */
    protected static <T> T onItsModelThread(com.humanfactor.emf.repository.client.ProjectSpace space,
            java.util.function.Function<com.humanfactor.emf.repository.model.Project, T> read) {
        return space.onModelThread(() -> read.apply(space.project()));
    }

    /**
     * Opens the bot with the workbench window active.
     *
     * <h2>Why every class activates the window first</h2>
     * Under xvfb there is no window manager, so nothing gives focus back to the workbench window when a dialog or a
     * test's own shell closes. The window stays inactive until something calls {@code forceActive()}, and SWTBot's
     * {@code activeShell()} — which {@code bot.menu(...)} and native input go through — then finds nothing. Which
     * classes met that depended on which class ran before them, and Tycho runs classes in filesystem order, which
     * differs between machines: on GitHub's runner {@code ConnectDialogTest}, {@code NativeClicksInTheModelExplorer…}
     * and {@code ANativeEnterOpensTheModelEditorTest} each followed a class that left the window inactive, and
     * failed, while the same suite passed in another container. Reproduced by running the classes in the runner's
     * order. {@code ServerCommitScenarioTest} already re-activated the window after itself; doing it here, before
     * each class, makes no class depend on its predecessor's manners.
     */
    @BeforeClass
    public static void openBot() {
        bot = new SWTWorkbenchBot();
        onUiThread((VoidResult) () -> {
            IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            if (window == null && PlatformUI.getWorkbench().getWorkbenchWindowCount() > 0) {
                window = PlatformUI.getWorkbench().getWorkbenchWindows()[0];
            }
            if (window != null) {
                window.getShell().forceActive();
            }
        });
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

    /**
     * Returns the workbench to a clean state for the next class — editors first, and without saving.
     *
     * <h2>Why resetWorkbench is not enough on its own</h2>
     * It closes editors the polite way, and a generated EMF editor over a live model is dirty as soon as anything
     * has been edited through it — the editor tracks a command-stack dirty state of its own, whatever the model's
     * durability does — so closing it raises a save prompt and the close does not happen. The editor then survives
     * into the next class, still open and still <em>active</em>.
     *
     * <p>That is not a tidiness problem, it is a correctness one for anything that waits on "an editor became
     * active": the wait would be satisfied by the leftover, and the test would proceed against the previous class's
     * model. Closing without saving happens on the UI thread, where the page can be told plainly not to prompt.
     *
     * <p>Hygiene rather than a fix for a diagnosed failure — no test is known to have lost to a leaked editor. It
     * is here because the mechanism is real and the cost is a few lines; {@code OpenModelScenarioTest} lost to a
     * sibling of it (opening another project's model, from the tree rather than from a leftover editor) and was
     * hard enough to find once.
     */
    @AfterClass
    public static void resetBot() {
        if (bot != null) {
            closeEditorsWithoutSaving();
            bot.resetWorkbench(); // then close stray shells and return to a clean perspective
            bot = null;
        }
    }

    /** Closes every open editor, discarding unsaved changes, so no dirty editor can outlive its test class. */
    protected static void closeEditorsWithoutSaving() {
        onUiThread((VoidResult) () -> {
            for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
                for (IWorkbenchPage page : window.getPages()) {
                    page.closeAllEditors(false); // false = do not prompt to save
                }
            }
        });
    }

    /**
     * Commits {@code projectId} through the real Commit dialog, as a user does: select the project's Model Explorer
     * row, run the Commit command, type {@code message}, confirm, and dismiss the report. Shared by the tests that
     * need what the dialog sends, not merely what a gateway would.
     */
    protected static void commitThroughTheDialog(String projectId, String message) {
        SWTBotView explorer = bot.viewById("com.vellum.workbench.ui.modelExplorer");
        explorer.show();
        SWTBotTree tree = showViewTree("com.vellum.workbench.ui.modelExplorer");
        SWTBotTreeItem row = null;
        for (SWTBotTreeItem candidate : tree.getAllItems()) {
            if (candidate.getText().contains(projectId)) {
                row = candidate;
            }
        }
        assertNotNull("no Model Explorer row for " + projectId, row);
        row.select();
        UIThreadRunnable.asyncExec((VoidResult) () -> {
            try {
                PlatformUI.getWorkbench().getService(org.eclipse.ui.handlers.IHandlerService.class)
                        .executeCommand("com.vellum.workbench.ui.commit", null);
            } catch (Exception failed) {
                throw new RuntimeException("could not run Commit", failed);
            }
        });
        SWTBotShell commit = bot.shell("Commit Changes");
        commit.activate();
        onUiThread((VoidResult) () ->
                setMultiLineText(org.eclipse.swt.widgets.Display.getCurrent().getActiveShell(), message));
        commit.bot().button("OK").click();
        SWTBotShell done = bot.shell("Commit");
        done.activate();
        done.bot().button("OK").click();
    }

    private static boolean setMultiLineText(Control control, String value) {
        if (control instanceof Text text && (text.getStyle() & SWT.MULTI) != 0) {
            text.setText(value);
            return true;
        }
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                if (setMultiLineText(child, value)) {
                    return true;
                }
            }
        }
        return false;
    }
}
