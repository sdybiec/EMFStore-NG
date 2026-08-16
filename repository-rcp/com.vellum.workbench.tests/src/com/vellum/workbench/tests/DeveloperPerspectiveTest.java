package com.vellum.workbench.tests;

import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.WorkbenchException;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;

/**
 * The Developer perspective (M10; drill-down {@code vellum-rcp-developer-perspective.md}) lays out the diagnostics
 * views: the Change-Package Inspector, the Sync Trace, and the Server Status. Switching to it must open all three.
 * Restores the Modeling perspective afterwards so the shared workbench is left as the other test classes expect.
 *
 * <p>The perspective is opened through {@link IWorkbench#showPerspective} on the UI thread, not via SWTBot's
 * {@code perspectiveByLabel}/{@code perspectiveById}: both of those route through an SWTBot helper that indexes the
 * window's open-perspective list and throws {@code IndexOutOfBoundsException} when it is momentarily empty (as it is
 * right after the previous test class resets the workbench). The platform API opens the perspective directly by id.
 */
public class DeveloperPerspectiveTest extends WorkbenchBotTest {

    private static final String DEVELOPER_PERSPECTIVE_ID = "com.vellum.workbench.dev.perspective.developer";
    private static final String MODELING_PERSPECTIVE_ID = "com.vellum.workbench.app.perspective.modeling";

    @BeforeClass
    public static void openDeveloperPerspective() {
        showPerspective(DEVELOPER_PERSPECTIVE_ID);
    }

    @AfterClass
    public static void restoreModelingPerspective() {
        showPerspective(MODELING_PERSPECTIVE_ID);
    }

    private static void showPerspective(String perspectiveId) {
        UIThreadRunnable.syncExec(() -> {
            IWorkbench workbench = PlatformUI.getWorkbench();
            try {
                workbench.showPerspective(perspectiveId, workbench.getActiveWorkbenchWindow());
            } catch (WorkbenchException e) {
                throw new IllegalStateException("Could not open perspective " + perspectiveId, e);
            }
        });
    }

    @Test
    public void developerPerspectiveShowsTheDiagnosticsViews() {
        assertNotNull("Change-Package Inspector", bot.viewByTitle("Change-Package Inspector"));
        assertNotNull("Sync Trace", bot.viewByTitle("Sync Trace"));
        assertNotNull("Server Status", bot.viewByTitle("Server Status"));
    }
}
