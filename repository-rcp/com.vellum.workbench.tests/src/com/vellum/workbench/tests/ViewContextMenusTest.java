package com.vellum.workbench.tests;

import org.eclipse.swtbot.swt.finder.widgets.SWTBotTable;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;

/**
 * The Model Repositories (M4) and History Browser (M7) views carry their milestone actions on their context menus:
 * Checkout / Checkout Branch / Delete on server for a repository row, and Compare / Show All Versions / Open Version
 * for a history row. These are registered {@code plugin.xml} popup contributions, so they are present regardless of a
 * server connection; {@code contextMenu(...)} throws when an item is missing, which is the assertion.
 */
public class ViewContextMenusTest extends WorkbenchBotTest {

    @BeforeClass
    public static void showModelingPerspective() {
        bot.perspectiveByLabel(MODELING_PERSPECTIVE).activate(); // the M4/M7 views live in the Modeling perspective
    }

    @Test
    public void modelRepositoriesHasTheCheckoutAndDeleteActions() {
        SWTBotTable table = bot.viewByTitle("Model Repositories").bot().table();
        assertNotNull("Checkout", table.contextMenu("Checkout"));
        assertNotNull("Checkout Branch", table.contextMenu("Checkout Branch…"));
        assertNotNull("Delete on server", table.contextMenu("Delete on server…"));
    }

    @Test
    public void historyBrowserHasTheCompareAndOpenVersionActions() {
        SWTBotTable table = bot.viewByTitle("History Browser").bot().table();
        assertNotNull("Compare", table.contextMenu("Compare"));
        assertNotNull("Show All Versions", table.contextMenu("Show All Versions"));
        assertNotNull("Open Version", table.contextMenu("Open Version (Read-Only)"));
    }
}
