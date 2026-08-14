package com.vellum.workbench.app;

import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Stop Local Vellum action (M3; drill-down {@code vellum-rcp-local-server-and-acl.md}, Part A): shuts down the
 * bundled Local Vellum child JVM and clears the workbench's repository session (the session pointed at it). A no-op
 * with a note when no local server is running.
 */
public final class StopLocalServerHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        if (!LocalServer.isRunning()) {
            MessageDialog.openInformation(shell, "Local Vellum", "No local server is running.");
            return null;
        }
        LocalServer.stopIfRunning();
        WorkbenchSession.setRepositorySession(null); // the session was pointed at the local server
        MessageDialog.openInformation(shell, "Local Vellum", "Local Vellum stopped.");
        return null;
    }
}
