package com.vellum.workbench.tests;

import org.junit.Test;

import static org.junit.Assert.assertFalse;

/**
 * With no server connection (the harness starts disconnected), the server-sync actions guard by <b>enablement</b>:
 * Commit and Update on the Vellum menu are disabled until a session exists. Their handlers declare
 * {@code enabledWhen} = {@code isConnected AND onServerProjectSelected} in {@code com.vellum.workbench.ui/plugin.xml},
 * so disconnected (and with nothing selected) the menu items are greyed out rather than clickable. This drives that
 * guard through the real menu → command-enablement path without a server.
 */
public class DisconnectedActionsTest extends WorkbenchBotTest {

    @Test
    public void commitIsDisabledWithoutAConnection() {
        assertFalse("Commit… must be disabled when disconnected",
                bot.menu(VELLUM_MENU).menu("Commit…").isEnabled());
    }

    @Test
    public void updateIsDisabledWithoutAConnection() {
        assertFalse("Update… must be disabled when disconnected",
                bot.menu(VELLUM_MENU).menu("Update…").isEnabled());
    }
}
