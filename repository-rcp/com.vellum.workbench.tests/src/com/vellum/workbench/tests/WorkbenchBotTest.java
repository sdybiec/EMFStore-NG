package com.vellum.workbench.tests;

import org.eclipse.swtbot.eclipse.finder.SWTWorkbenchBot;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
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

    @AfterClass
    public static void resetBot() {
        if (bot != null) {
            bot.resetWorkbench(); // close stray shells/editors and return to a clean state for the next class
            bot = null;
        }
    }
}
