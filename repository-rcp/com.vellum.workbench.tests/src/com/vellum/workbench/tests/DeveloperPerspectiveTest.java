package com.vellum.workbench.tests;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;

/**
 * The Developer perspective (M10; drill-down {@code vellum-rcp-developer-perspective.md}) lays out the diagnostics
 * views: the Change-Package Inspector, the Sync Trace, and the Server Status. Switching to it must open all three.
 * Restores the Modeling perspective afterwards so the shared workbench is left as the other test classes expect.
 *
 * <p>Perspectives are activated by <b>id</b> (not label): {@code perspectiveById} resolves the descriptor from the
 * registry and opens it even when it is not already among the window's open perspectives — activating a not-yet-open
 * perspective by label trips an SWTBot lookup that indexes an empty open-perspective list.
 */
public class DeveloperPerspectiveTest extends WorkbenchBotTest {

    private static final String DEVELOPER_PERSPECTIVE_ID = "com.vellum.workbench.dev.perspective.developer";
    private static final String MODELING_PERSPECTIVE_ID = "com.vellum.workbench.app.perspective.modeling";

    @BeforeClass
    public static void openDeveloperPerspective() {
        bot.perspectiveById(DEVELOPER_PERSPECTIVE_ID).activate();
    }

    @AfterClass
    public static void restoreModelingPerspective() {
        bot.perspectiveById(MODELING_PERSPECTIVE_ID).activate();
    }

    @Test
    public void developerPerspectiveShowsTheDiagnosticsViews() {
        assertNotNull("Change-Package Inspector", bot.viewByTitle("Change-Package Inspector"));
        assertNotNull("Sync Trace", bot.viewByTitle("Sync Trace"));
        assertNotNull("Server Status", bot.viewByTitle("Server Status"));
    }
}
