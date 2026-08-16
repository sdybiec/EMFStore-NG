package com.vellum.workbench.tests;

import org.eclipse.swtbot.swt.finder.widgets.SWTBotMenu;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;

/**
 * Verifies the Vellum menu carries the milestone actions users drive from the menu bar (M4/M5, M2): the sync actions
 * (Connect/Disconnect, Checkout/Checkout Branch, Share, Commit, Update) and the EMF onboarding actions (Register
 * Metamodel, Import Model), the latter on the menu's "admin" group ({@code menu:com.vellum.workbench.menu?after=admin}
 * in {@code com.vellum.workbench.emf/plugin.xml}). Structural — it exercises the {@code plugin.xml} menu contributions
 * against the running product without needing a server. Labels carry an ellipsis (…) where the action opens a dialog.
 */
public class WorkbenchMenusTest extends WorkbenchBotTest {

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

    @Test
    public void vellumMenuHasTheEmfOnboardingActions() {
        SWTBotMenu vellum = bot.menu(VELLUM_MENU);
        assertNotNull("Register Metamodel", vellum.menu("Register Metamodel…"));
        assertNotNull("Import Model", vellum.menu("Import Model…"));
    }
}
