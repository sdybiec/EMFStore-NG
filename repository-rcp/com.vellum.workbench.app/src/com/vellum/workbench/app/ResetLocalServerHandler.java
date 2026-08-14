package com.vellum.workbench.app;

import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Reset Local Vellum action (drill-down {@code vellum-rcp-local-server-and-acl.md}, Part A): deletes the bundled
 * server's durable state — its H2 database of projects, history, and ACL grants, plus the run-record — so the next
 * Start begins from an empty server. Destructive and irreversible, so it confirms first.
 *
 * <p>Enabled only when no local server is running or launching ({@code serverBusy == false}), so the database file
 * is not held open while it is deleted. Projects the user has checked out remain in the workspace (they are durable,
 * client-side) but must be shared again after a reset, since the server has forgotten them.
 */
public final class ResetLocalServerHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        if (LocalServer.isBusy()) {
            MessageDialog.openInformation(shell, "Reset Local Vellum", "Stop the local server before resetting it.");
            return null;
        }
        boolean confirmed = MessageDialog.openConfirm(shell, "Reset Local Vellum",
                "This permanently deletes all data on your local Vellum server — every project, its history, and its "
                        + "permissions. Projects you have checked out stay in your workspace with their content; to "
                        + "put one back on the server, right-click it in the Model Explorer → Make Local, then Share."
                        + "\n\nThis cannot be undone. Continue?");
        if (!confirmed) {
            return null;
        }
        WorkbenchSession.setRepositorySession(null); // any session pointed at the local server is now void
        boolean cleared = ChildProcessServerLauncher.deleteDurableState();
        if (cleared) {
            MessageDialog.openInformation(shell, "Reset Local Vellum",
                    "Local Vellum was reset. The next Start begins with an empty server.");
        } else {
            MessageDialog.openWarning(shell, "Reset Local Vellum",
                    "Local Vellum data could not be fully deleted (some files may still be in use). "
                            + "Close anything using it and try again.");
        }
        return null;
    }
}
