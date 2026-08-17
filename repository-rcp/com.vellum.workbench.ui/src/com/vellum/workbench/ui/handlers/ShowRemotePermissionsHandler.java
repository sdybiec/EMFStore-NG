package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.PermissionsView;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositorySession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Permissions… from the Model Repositories view (P4; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.4): brings the M8 {@link PermissionsView} forward and scopes
 * it to the <b>selected remote project</b> — parity with EMFStore's per-project ACL entry point, reusing the existing
 * view rather than a second admin surface. The remote project need not be checked out locally, and its ACL is read on
 * its <b>owning server's</b> session (P2 session-awareness), not merely the active connection.
 */
public final class ShowRemotePermissionsHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        String projectId = Checkouts.selectedProjectId(event);
        RepositorySession session = Checkouts.sessionFor(event);
        if (projectId == null || session == null) {
            return null;
        }
        try {
            IWorkbenchPage page = HandlerUtil.getActiveWorkbenchWindowChecked(event).getActivePage();
            IViewPart view = page.showView(PermissionsView.ID);
            if (view instanceof PermissionsView permissions) {
                permissions.showProject(projectId, session);
            }
        } catch (PartInitException | ExecutionException failed) {
            MessageDialog.openError(HandlerUtil.getActiveShell(event), "Permissions",
                    "Could not open the Permissions view.\n\n" + failed.getMessage());
        }
        return null;
    }
}
