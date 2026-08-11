package com.vellum.workbench.tests;

import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.junit.Test;

/**
 * With no server connection (the harness starts disconnected), the sync actions guard rather than fail: invoking
 * Commit or Update from the Vellum menu opens an information dialog telling the user to connect first (M5 handlers'
 * {@code session == null} guard). Drives the guard end-to-end through the real menu → handler → dialog path without a
 * server. Each test dismisses its dialog so the next one starts clean.
 */
public class DisconnectedActionsTest extends WorkbenchBotTest {

    @Test
    public void commitWithoutAConnectionAsksToConnect() {
        assertGuards("Commit…", "Commit");
    }

    @Test
    public void updateWithoutAConnectionAsksToConnect() {
        assertGuards("Update…", "Update");
    }

    /** Invoke {@code menuItem} on the Vellum menu and assert it opens a "connect first" info dialog titled {@code title}. */
    private void assertGuards(String menuItem, String title) {
        bot.menu(VELLUM_MENU).menu(menuItem).click();
        SWTBotShell dialog = bot.shell(title);
        try {
            dialog.activate();
            dialog.bot().label("Connect to a server first."); // throws (fails) if the guard message is absent
        } finally {
            dialog.bot().button("OK").click(); // dismiss so the modal does not leak into the next test
        }
    }
}
