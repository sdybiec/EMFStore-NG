package com.vellum.workbench.tests;

import org.eclipse.swtbot.swt.finder.exceptions.WidgetNotFoundException;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotMenu;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Pins the menu-bar taxonomy (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §5.1). Structural — it exercises
 * the {@code plugin.xml} menu contributions against the running product without needing a server. Labels carry an
 * ellipsis (…) where the action opens a dialog.
 *
 * <p>Three things are asserted, each guarding a decision that has drifted before:
 *
 * <ul>
 * <li><b>The placement rule.</b> File owns what crosses the <em>application</em> boundary (disk ↔ workspace) — Import
 *     / Export Model, Register Metamodel; the Vellum menu owns what crosses the <em>repository</em> boundary
 *     (workspace ↔ server) — Connect, Share, Checkout, Commit, Update. The rule was stated in §5.1 but the
 *     contributions had drifted onto the Vellum menu; these tests are what stop that recurring.</li>
 * <li><b>No inherited tooling menus.</b> {@code org.eclipse.search} / {@code org.eclipse.debug.ui} declare action sets
 *     with {@code visible="true"}, so a "Search" or "Run" menu appears in any RCP app whose runtime resolves them. The
 *     {@code org.eclipse.ui.activities} block in {@code com.vellum.workbench.app} filters them; this asserts the
 *     filter actually bites, since it fails open (the menus simply return) if a pattern stops matching.</li>
 * </ul>
 */
public class WorkbenchMenusTest extends WorkbenchBotTest {

    private static final String FILE_MENU = "File";

    @Test
    public void vellumMenuHasTheSyncActions() {
        SWTBotMenu vellum = bot.menu(VELLUM_MENU);
        assertNotNull("Connect", vellum.menu("Connect…"));
        assertNotNull("Disconnect", vellum.menu("Disconnect"));
        assertNotNull("Checkout", vellum.menu("Checkout"));
        assertNotNull("Checkout Branch", vellum.menu("Checkout Branch…"));
        assertNotNull("Share", vellum.menu("Share…"));
        assertNotNull("Commit", vellum.menu("Commit…"));
        assertNotNull("Update", vellum.menu("Update…"));
    }

    /** The disk ↔ workspace actions live on File, where an Eclipse user reaches for them by reflex. */
    @Test
    public void fileMenuHasTheEmfOnboardingActions() {
        SWTBotMenu file = bot.menu(FILE_MENU);
        assertNotNull("Import Model", file.menu("Import Model…"));
        assertNotNull("Export Model", file.menu("Export Model…"));
        assertNotNull("Register Metamodel", file.menu("Register Metamodel…"));
    }

    /**
     * The other half of the rule: the onboarding actions moved off the Vellum menu and must not creep back, which is
     * exactly the drift that produced two contradictory records of where they belong.
     */
    @Test
    public void vellumMenuNoLongerCarriesTheOnboardingActions() {
        SWTBotMenu vellum = bot.menu(VELLUM_MENU);
        assertNoItem(vellum, "Import Model…");
        assertNoItem(vellum, "Export Model…");
        assertNoItem(vellum, "Register Metamodel…");
    }

    /** The sample loader is a demo affordance, not a document operation — it stays on the Vellum menu. */
    @Test
    public void vellumMenuKeepsTheSampleLoader() {
        assertNotNull(bot.menu(VELLUM_MENU).menu("Load Example: Gutenberg Library"));
    }

    /**
     * Manage Local Data (ADR 0016) is on the Vellum menu's admin group — it administers the workspace rather than
     * moving a document across a boundary, so neither half of the File/Vellum rule claims it — and it is
     * <b>enabled while disconnected</b>, since local storage is exactly what a user manages when the server is
     * unreachable.
     */
    @Test
    public void vellumMenuOffersManageLocalDataWhileDisconnected() {
        SWTBotMenu item = bot.menu(VELLUM_MENU).menu("Manage Local Data…");
        assertNotNull("Manage Local Data", item);
        assertTrue("Manage Local Data must stay enabled with no server session", item.isEnabled());
    }

    /** Platform tooling menus the workbench never uses must not appear beside its own (activities filter). */
    @Test
    public void inheritedPlatformToolingMenusAreFilteredOut() {
        assertNoTopLevelMenu("Run");
        assertNoTopLevelMenu("Search");
    }

    private static void assertNoTopLevelMenu(String label) {
        try {
            bot.menu(label);
        } catch (WidgetNotFoundException absent) {
            return; // the expected outcome — the menu is filtered
        }
        fail("top-level menu '" + label + "' is present; the org.eclipse.ui.activities filter in "
                + "com.vellum.workbench.app/plugin.xml is no longer matching its contributing bundle");
    }

    private static void assertNoItem(SWTBotMenu menu, String label) {
        try {
            menu.menu(label);
        } catch (WidgetNotFoundException absent) {
            return; // the expected outcome — the item moved to File
        }
        fail("'" + label + "' is still on the Vellum menu; it crosses the disk ↔ workspace boundary, so it belongs "
                + "on File (vellum-rcp-scaffolding-and-shell.md §5.1)");
    }
}
