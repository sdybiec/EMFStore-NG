package com.vellum.workbench.tests;

import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;

/**
 * The Model Repositories (M4) and History Browser (M7) views carry their milestone actions on their context menus:
 * Checkout Project / Checkout Branch / Delete on server for a repository row, and Compare / Show All Versions /
 * Open Version for a history row. These are {@code plugin.xml} popup contributions, present regardless of a server
 * connection; {@code contextMenu(...)} finds the item by label (it does not require the item to be enabled), which is
 * the assertion. Both views live in the Modeling perspective's auxiliary folder as tabs, so each is brought to the
 * front with {@code show()} before its widget is queried. Both are now {@code TreeViewer}s — Model Repositories is a
 * server root + project rows (task #60); the History Browser is a lazy tree of versions that expand into their
 * change package (history-browser tree Phase 1).
 */
public class ViewContextMenusTest extends WorkbenchBotTest {

    private static final String MODEL_REPOSITORIES_VIEW_ID = "com.vellum.workbench.ui.modelRepositories";
    private static final String HISTORY_BROWSER_VIEW_ID = "com.vellum.workbench.ui.historyBrowser";

    @BeforeClass
    public static void showModelingPerspective() {
        bot.perspectiveById("com.vellum.workbench.app.perspective.modeling").activate();
    }

    @Test
    public void modelRepositoriesHasTheCheckoutAndDeleteActions() {
        SWTBotView view = bot.viewById(MODEL_REPOSITORIES_VIEW_ID);
        view.show();
        SWTBotTree tree = view.bot().tree();
        assertNotNull("Checkout Project…", tree.contextMenu("Checkout Project…"));
        assertNotNull("Checkout Branch…", tree.contextMenu("Checkout Branch…"));
        assertNotNull("Delete on server…", tree.contextMenu("Delete on server…"));
    }

    @Test
    public void historyBrowserHasTheCompareAndOpenVersionActions() {
        SWTBotView view = bot.viewById(HISTORY_BROWSER_VIEW_ID);
        view.show();
        SWTBotTree tree = view.bot().tree();
        assertNotNull("Compare", tree.contextMenu("Compare"));
        assertNotNull("Show All Versions", tree.contextMenu("Show All Versions"));
        assertNotNull("Open Version (Read-Only)", tree.contextMenu("Open Version (Read-Only)"));
    }
}
