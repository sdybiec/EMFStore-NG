package com.vellum.workbench.minimal.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * End-to-end SWTBot verification that the minimal model-editor shell (VellumShell) actually launches and hosts the
 * three server views plus the Vellum ▸ Connect menu. Unlike {@code com.vellum.workbench.tests}, tycho-surefire here
 * launches the <b>minimal</b> product/application ({@code com.vellum.workbench.minimal.product} /
 * {@code .application}), so this exercises {@code MinimalWorkbenchAdvisor} / {@code EditorPerspectiveFactory} /
 * {@code MinimalActionBarAdvisor} in the real shell rather than the full workbench. Requires a display
 * ({@code xvfb-run}).
 */
@RunWith(SWTBotJunit4ClassRunner.class)
public class MinimalShellSmokeTest {

    private static final String MINIMAL_PERSPECTIVE = "com.vellum.workbench.minimal.editorPerspective";
    private static final String MODEL_EXPLORER = "com.vellum.workbench.ui.modelExplorer";
    private static final String MODEL_REPOSITORIES = "com.vellum.workbench.ui.modelRepositories";
    private static final String HISTORY_BROWSER = "com.vellum.workbench.ui.historyBrowser";
    private static final String PERMISSIONS = "com.vellum.workbench.ui.permissions";

    private static SWTWorkbenchBot bot;

    @BeforeClass
    public static void openBot() {
        bot = new SWTWorkbenchBot();
    }

    @AfterClass
    public static void resetBot() {
        if (bot != null) {
            bot.resetWorkbench();
            bot = null;
        }
    }

    @Test
    public void theShellLaunchesInTheMinimalEditorPerspective() {
        String perspectiveId = UIThreadRunnable.syncExec((Result<String>) () ->
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().getPerspective().getId());
        assertEquals("the minimal shell opens its single editor perspective", MINIMAL_PERSPECTIVE, perspectiveId);
    }

    @Test
    public void theThreeServerViewsAndModelExplorerConstructInTheShell() {
        // showView materializes each view part in the running minimal shell — a placeholder (Permissions) or a
        // laid-out view (the rest) alike. Each returning non-null with the right id proves its createPartControl ran
        // without the full-app-only wiring, i.e. the hosting is real, not just declared.
        assertViewOpens(MODEL_EXPLORER);
        assertViewOpens(MODEL_REPOSITORIES);
        assertViewOpens(HISTORY_BROWSER);
        assertViewOpens(PERMISSIONS);
        SWTUtils.captureScreenshot("target/screenshots/minimal-shell-hosts-server-views.png");
    }

    @Test
    public void theVellumMenuIsPresentAsTheConnectHost() {
        // The top-level Vellum menu is the host for the ui bundle's Connect/Disconnect/… contributions; its presence
        // in the minimal shell's menu bar is what makes the hosted server views reachable/usable.
        assertNotNull("the shell's menu bar carries the Vellum menu", bot.menu("Vellum"));
    }

    private static void assertViewOpens(String viewId) {
        IViewPart view = UIThreadRunnable.syncExec((Result<IViewPart>) () -> {
            try {
                IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
                return page.showView(viewId);
            } catch (Exception failed) {
                return null;
            }
        });
        assertNotNull("view '" + viewId + "' opens in the minimal shell", view);
        assertEquals("view '" + viewId + "' has the expected id", viewId, view.getSite().getId());
    }
}
