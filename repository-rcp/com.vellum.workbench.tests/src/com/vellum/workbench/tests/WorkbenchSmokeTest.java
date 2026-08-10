package com.vellum.workbench.tests;

import org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertNotNull;

/**
 * A smoke test that the assembled Vellum Workbench product launches into a usable shell (M11; drill-down
 * {@code vellum-rcp-packaging-and-tests.md}). Runs under Tycho's UI harness against the product + application, driven
 * by SWTBot: the default Modeling perspective must open with the Model Explorer, the two auxiliary views declared by
 * the perspective, and the Vellum menu. This exercises the M0/M1 shell wiring end-to-end (advisors → perspective →
 * views/menus) that the headless kit tests cannot reach.
 *
 * <p>Requires a display; on headless CI run the Tycho build under {@code xvfb-run}.
 */
@RunWith(SWTBotJunit4ClassRunner.class)
public class WorkbenchSmokeTest {

    private static SWTWorkbenchBot bot;

    @BeforeClass
    public static void openWorkbench() {
        bot = new SWTWorkbenchBot();
        bot.resetActivePerspective();
    }

    @AfterClass
    public static void close() {
        if (bot != null) {
            bot.resetWorkbench();
        }
    }

    @Test
    public void theModelingPerspectiveOpensWithItsViews() {
        assertNotNull("Model Explorer view is present", bot.viewByTitle("Model Explorer"));
        assertNotNull("Model Repositories view is present", bot.viewByTitle("Model Repositories"));
        assertNotNull("History Browser view is present", bot.viewByTitle("History Browser"));
    }

    @Test
    public void theVellumMenuIsPresent() {
        assertNotNull("Vellum menu is present", bot.menu("Vellum"));
    }
}
