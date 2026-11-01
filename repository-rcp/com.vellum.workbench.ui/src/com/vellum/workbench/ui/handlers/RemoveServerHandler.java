package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositoryServerNode;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SavedServer;
import com.vellum.workbench.ui.session.SavedServerRegistry;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Remove Server action (P3 saved-servers registry; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.3): permanently forgets the selected server definition, so
 * its root leaves the Model Repositories tree. Blocked while a local project is still checked out from that server
 * (mirroring EMFStore's remove-repository guard) — the user must remove the checkout first. If the server is
 * connected, it is disconnected first, then its definition is removed.
 */
public final class RemoveServerHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        if (!(HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection)
                || !(selection.getFirstElement() instanceof RepositoryServerNode node)) {
            return null;
        }
        Shell shell = HandlerUtil.getActiveShell(event);
        SavedServer saved = node.saved();

        if (Checkouts.checkedOutFrom(WorkbenchSession.workspaceView(), saved.host())) {
            MessageDialog.openInformation(shell, "Remove Server",
                    "Projects checked out from " + saved.label() + " are still in the workspace.\n\n"
                            + "Remove those local checkouts first, then remove the server.");
            return null;
        }
        if (!MessageDialog.openConfirm(shell, "Remove Server",
                "Forget the saved server " + saved.label() + "?\n\n"
                        + "This only removes it from this list; nothing on the server is changed.")) {
            return null;
        }

        // Disconnect a connected server before forgetting it, so no live session outlives its definition.
        RepositorySession session = node.session();
        if (session != null) {
            // Off the display thread, for the reason DisconnectHandler records: a swallowed failure is still a wait.
            BackgroundWork.run(shell, "Disconnecting…", () -> session.client().logout());
            session.connection().logout(); // local; no round trip
            WorkbenchSession.removeRepositorySession(session);
        }
        SavedServerRegistry.remove(saved.host(), saved.port());
        return null;
    }
}
