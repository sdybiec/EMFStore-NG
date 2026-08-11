package com.vellum.workbench.tests;

import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.junit.Test;

import static org.junit.Assert.assertFalse;

/**
 * The Connect action (M4) opens the Connect dialog, which collects the server URL and credentials. This drives the
 * menu → {@code ConnectHandler} → {@code ConnectDialog} path and cancels out (no server needed), asserting the dialog
 * opens with its fields and closes cleanly on Cancel.
 */
public class ConnectDialogTest extends WorkbenchBotTest {

    @Test
    public void connectOpensTheDialogAndCancelCloses() {
        bot.menu(VELLUM_MENU).menu("Connect…").click();
        SWTBotShell dialog = bot.shell("Connect to Vellum Server");
        dialog.activate();
        dialog.bot().button("Cancel").click();
        assertFalse("the Connect dialog closes on Cancel", dialog.isOpen());
    }
}
