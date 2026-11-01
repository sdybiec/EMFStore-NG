package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.ModelRepositoriesView;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositorySession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Delete-on-server action (M4; drill-down {@code vellum-rcp-share-checkout.md} §3): permanently deletes the
 * project selected in the Model Repositories view on the server — its version log, branches, and ACL. Destructive
 * and ADMINISTER-gated, so it requires a <b>typed confirmation</b> equal to the project id (mirroring delete-tenant);
 * the server enforces the same. On success the repositories view refreshes to drop the project.
 */
public final class DeleteProjectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = Checkouts.sessionFor(event);
        if (session == null) {
            MessageDialog.openInformation(shell, "Delete on server", "Connect to a server first.");
            return null;
        }
        String projectId = Checkouts.selectedProjectId(event);
        if (projectId == null) {
            MessageDialog.openInformation(shell, "Delete on server",
                    "Select a project in the Model Repositories view.");
            return null;
        }

        InputDialog confirm = new InputDialog(shell, "Delete on server",
                "This permanently deletes '" + projectId + "' on the server — its version history, branches, and "
                        + "access control.\n\nType the project id to confirm:",
                "", input -> projectId.equals(input) ? null : "Type '" + projectId + "' exactly to confirm.");
        if (confirm.open() != Window.OK) {
            return null;
        }

        try {
            var sessionId = session.connection().session().orElseThrow().session();
            // Off the display thread: the delete is a round trip. The confirmation above and the report below are
            // the parts that belong on this thread, and they already were.
            BackgroundWork.run(shell, "Deleting " + projectId + " on the server…",
                    () -> session.repositories().deleteProject(sessionId, projectId, confirm.getValue()));
            ModelRepositoriesView.refreshAllAsync(); // re-list so the project drops — without collapsing other roots
            MessageDialog.openInformation(shell, "Delete on server", "Deleted " + projectId + " on the server.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Delete failed",
                    "Could not delete " + projectId + " on the server.\n\n" + failed.getMessage());
        }
        return null;
    }
}
