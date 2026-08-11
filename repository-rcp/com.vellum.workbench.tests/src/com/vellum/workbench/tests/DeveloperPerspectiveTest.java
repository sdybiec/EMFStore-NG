package com.vellum.workbench.tests;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;

/**
 * The Developer perspective (M10; drill-down {@code vellum-rcp-developer-perspective.md}) lays out the diagnostics
 * views: the Change-Package Inspector, the Sync Trace, and the Server Status. Switching to it must open all three.
 * Restores the Modeling perspective afterwards so the shared workbench is left as the other test classes expect.
 */
public class DeveloperPerspectiveTest extends WorkbenchBotTest {

    @BeforeClass
    public static void openDeveloperPerspective() {
        bot.perspectiveByLabel("Developer").activate();
    }

    @AfterClass
    public static void restoreModelingPerspective() {
        bot.perspectiveByLabel(MODELING_PERSPECTIVE).activate();
    }

    @Test
    public void developerPerspectiveShowsTheDiagnosticsViews() {
        assertNotNull("Change-Package Inspector", bot.viewByTitle("Change-Package Inspector"));
        assertNotNull("Sync Trace", bot.viewByTitle("Sync Trace"));
        assertNotNull("Server Status", bot.viewByTitle("Server Status"));
    }
}
